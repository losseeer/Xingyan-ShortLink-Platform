package com.xingyan.shortlink.admin.ua;

import com.xingyan.shortlink.admin.link.BizException;
import com.xingyan.shortlink.admin.link.XslBase;
import com.xingyan.shortlink.common.error.ErrorCode;
import com.xingyan.shortlink.common.risk.RiskContract;
import com.xingyan.shortlink.common.route.UaContainer;
import com.xingyan.shortlink.common.route.UaDevice;
import com.xingyan.shortlink.common.route.UaFeatureContract;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * UA 特征表的行式真源（DESIGN 6.2，M4-05）。
 *
 * <p><b>这一格把"配错就起不来"搬到了"配错就存不进"</b>。M2-32 那句约束依赖一个前提：特征是随进程
 * 启动读进来的，所以启动时机覆盖了全部配置。特征迁进表以后一天里可以改十次、一次都不重启，
 * 启动校验覆盖不到这些变更——护栏必须写在写上，否则一条 {@code feature_key=instgrma} 的拼写错误
 * 造成的症状是"微信/抖音流量一起变成 unknown"，而它在接口上是全绿的。
 * 读侧（{@code UaFeatureSource}）遇到认不出的 key 只会跳过并计数，那是第二道保险，不是替代。
 *
 * <p>整体替换（PUT）与路由规则、评分规则同语义：一次请求描述"以后应该是哪几行"，没提交的就是删掉。
 * 但<b>不允许把一个维度清空</b>——空表等于所有流量判 unknown，那与"这条链接没规则"不是同一种落空。
 *
 * <p>失效广播复用评分那条 {@code xsl:risk:evict}：它的语义是"判定依据变了，去重读字典"，
 * 两张表都属于它，载荷不带判别位（DESIGN 6.2 的 M4-05 那条写了为什么不判别）。
 */
@Component
public class UaFeatureService {

    private static final Logger log = LoggerFactory.getLogger(UaFeatureService.class);
    private static final int MAX_ROWS = 32;
    private static final int MAX_TOKENS = 32;
    private static final String SELECT_ALL =
            "SELECT dim, seq, feature_key, tokens FROM " + UaFeatureContract.TABLE + " ORDER BY dim ASC, seq ASC";
    private static final String UPSERT =
            "INSERT INTO " + UaFeatureContract.TABLE + " (dim, seq, feature_key, tokens) VALUES (?, ?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE feature_key = VALUES(feature_key), tokens = VALUES(tokens)";

    private final JdbcTemplate base;
    private final StringRedisTemplate redis;
    private final MeterRegistry registry;

    /** 两个构造函数的 @Component 必须自己标 @Autowired（同 {@code RiskRuleService}，那条是 make up 的 --wait 抓到的）。 */
    @Autowired
    public UaFeatureService(@Value("${XSL_MYSQL_HOST:127.0.0.1}") String host,
                            @Value("${XSL_MYSQL_PORT:3307}") int port,
                            @Value("${XSL_MYSQL_USER:root}") String user,
                            @Value("${XSL_MYSQL_PASSWORD:}") String password,
                            StringRedisTemplate redis,
                            MeterRegistry registry) {
        this.base = new JdbcTemplate(XslBase.open(host, port, user, password, "xsl-ua-feature-db"));
        this.redis = redis;
        this.registry = registry;
    }

    /** 测试/运维用：外部已经连好 xsl_base 时直接注入。 */
    UaFeatureService(JdbcTemplate base, StringRedisTemplate redis, MeterRegistry registry) {
        this.base = base;
        this.redis = redis;
        this.registry = registry;
    }

    public List<Map<String, Object>> list() {
        List<Map<String, Object>> rows = new ArrayList<>();
        base.query(SELECT_ALL, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dim", rs.getString(1));
            m.put("seq", rs.getInt(2));
            m.put("key", rs.getString(3));
            m.put("tokens", rs.getString(4));
            rows.add(m);
            return null;
        });
        return rows;
    }

    /** 整体替换；{@code changed=false} 与 {@code true} 必须能区分（不发没必要的广播）。 */
    public Map<String, Object> replaceAll(List<RowForm> forms) {
        List<RowForm> valid;
        try {
            valid = validate(forms);
        } catch (BizException e) {
            registry.counter("xsl_ua_feature_total", "result", "rejected").increment();
            throw e;
        }
        String before = fingerprint(list());
        for (RowForm f : valid) {
            base.update(UPSERT, f.dim(), f.seq(), f.key(), f.tokens());
        }
        // 先写后删：反过来做的话，中途崩在一行上会留下一个空维度（所有流量判 unknown），
        // 而现在这个顺序最坏是多留一行旧数据，读侧还认得它。
        StringBuilder keep = new StringBuilder("DELETE FROM " + UaFeatureContract.TABLE + " WHERE NOT (");
        List<Object> args = new ArrayList<>();
        for (int i = 0; i < valid.size(); i++) {
            if (i > 0) {
                keep.append(" OR ");
            }
            keep.append("(dim = ? AND seq = ?)");
            args.add(valid.get(i).dim());
            args.add(valid.get(i).seq());
        }
        keep.append(")");
        base.update(keep.toString(), args.toArray());

        List<Map<String, Object>> after = list();
        String now = fingerprint(after);
        boolean changed = !now.equals(before);
        if (changed) {
            try {
                redis.convertAndSend(RiskContract.EVICT_CHANNEL, RiskContract.EVICT_PAYLOAD);
            } catch (RuntimeException e) {
                log.warn("[ua] 失效广播发送失败（特征已保存，jump 侧到 refresh-seconds 上限后自行刷新）：{}",
                        e.getMessage());
            }
        }
        registry.counter("xsl_ua_feature_total", "result", changed ? "applied" : "noop").increment();
        log.info("[ua] 特征表整体替换：{} 行，version {} → {}，广播 {}",
                valid.size(), before, now, changed ? "已发" : "无需发");
        return Map.of("changed", changed, "features", after, "version", now);
    }

    /** 校验：任一行非法就整批 400，库里一行不动。 */
    private List<RowForm> validate(List<RowForm> forms) {
        if (forms == null || forms.isEmpty()) {
            throw bad("特征表不能整体置空：空表＝所有流量都判成 unknown，动态路由会静默全走 default");
        }
        if (forms.size() > MAX_ROWS) {
            throw bad("一次最多提交 " + MAX_ROWS + " 行（两个维度各自按 seq 求值，行数不是拿来试错的）");
        }
        Set<String> seenSeq = new LinkedHashSet<>();
        Set<String> seenKey = new LinkedHashSet<>();
        Map<String, Integer> perDim = new LinkedHashMap<>();
        List<RowForm> out = new ArrayList<>();
        for (RowForm f : forms) {
            String dim = UaFeatureContract.dim(f.dim()).orElse(null);
            if (dim == null) {
                throw bad("dim '" + f.dim() + "' 不认识；可用值：" + String.join("|", UaFeatureContract.DIMS));
            }
            String key = f.key() == null ? "" : f.key().trim().toLowerCase(Locale.ROOT);
            if ("unknown".equals(key)) {
                throw bad("不允许把 key 配成 unknown：它是「全不命中」的兜底值，写进表等于把可识别的流量伪装成不可识别");
            }
            boolean known = dim.equals(UaFeatureContract.DIM_CONTAINER)
                    ? UaContainer.fromKey(key).isPresent() : UaDevice.fromKey(key).isPresent();
            if (!known) {
                throw bad(dim + " 的 key '" + f.key() + "' 不在词汇表里。可用值："
                        + vocabulary(dim)
                        + "。新增一个类别要同时动枚举与 route 条件值/统计取值三处（DESIGN 6.2），不是从这里加一行");
            }
            if (!seenKey.add(dim + ':' + key)) {
                throw bad(dim + " 的 key '" + key + "' 出现两次：同一个类别两份 token 时，谁先命中没人说得清（请并成一行）");
            }
            int seq = f.seq() == null ? -1 : f.seq();
            if (seq < 0 || seq > 9999) {
                throw bad(dim + '/' + key + " 的 seq 必须在 0–9999（同 dim 内升序求值，首个子串命中即定类）");
            }
            if (!seenSeq.add(dim + ':' + seq)) {
                throw bad(dim + " 的 seq " + seq + " 用了两次：顺序重了就只能靠数据库返回顺序决定命中哪条");
            }
            List<String> tokens = split(f.tokens());
            if (tokens.isEmpty()) {
                throw bad(dim + '/' + key + " 必须给出至少一个 token：一条没有 token 的特征永远匹配不上");
            }
            if (tokens.size() > MAX_TOKENS) {
                throw bad(dim + '/' + key + " 的 tokens 最多 " + MAX_TOKENS + " 段");
            }
            for (String t : tokens) {
                if (t.length() > 64) {
                    throw bad(dim + '/' + key + " 有一段 token 超过 64 字符");
                }
            }
            perDim.merge(dim, 1, Integer::sum);
            out.add(new RowForm(dim, seq, key, String.join(",", tokens)));
        }
        for (String dim : UaFeatureContract.DIMS) {
            if (!perDim.containsKey(dim)) {
                throw bad("提交的批次里没有 " + dim + " 维度的任何一行：那一边会被清空，"
                        + "所有流量在那个维度上都会判成 unknown（要停用某个类别，保留另一类即可）");
            }
        }
        return out;
    }

    /** 报错里给可用值，但**不含 unknown**：它是兜底值，列出来就等于邀请人把它抄进表（下一句就会被另一条校验挡下）。 */
    private static String vocabulary(String dim) {
        java.util.stream.Stream<String> keys = dim.equals(UaFeatureContract.DIM_CONTAINER)
                ? java.util.Arrays.stream(UaContainer.values()).map(UaContainer::key)
                : java.util.Arrays.stream(UaDevice.values()).map(UaDevice::key);
        return String.join("|", keys.filter(k -> !"unknown".equals(k)).toList());
    }

    private static List<String> split(String csv) {
        List<String> out = new ArrayList<>();
        for (String raw : (csv == null ? "" : csv).split(",")) {
            String v = raw.trim().toLowerCase(Locale.ROOT);
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
        return out;
    }

    private static String fingerprint(List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> r : rows) {
            sb.append(r.get("dim")).append('/').append(r.get("seq")).append('=')
                    .append(r.get("key")).append('[').append(r.get("tokens")).append("];");
        }
        return String.format("%08x", sb.toString().hashCode());
    }

    private static BizException bad(String msg) {
        return new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, msg);
    }

    @PreDestroy
    void close() {
        var ds = base.getDataSource();
        if (ds instanceof com.zaxxer.hikari.HikariDataSource h) {
            h.close();
        }
    }

    /** 提交进来的形状。字段名走 snake_case（与全站请求体一致）：dim / seq / key / tokens。 */
    public record RowForm(String dim, Integer seq, String key, String tokens) {
    }
}
