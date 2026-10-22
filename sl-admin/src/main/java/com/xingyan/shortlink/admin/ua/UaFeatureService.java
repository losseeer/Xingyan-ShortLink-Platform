package com.xingyan.shortlink.admin.ua;

import com.xingyan.shortlink.admin.dict.DictStore;
import com.xingyan.shortlink.admin.link.BizException;
import com.xingyan.shortlink.admin.link.XslBase;
import com.xingyan.shortlink.common.route.UaContainer;
import com.xingyan.shortlink.common.route.UaDevice;
import com.xingyan.shortlink.common.route.UaFeatureContract;
import com.xingyan.shortlink.common.util.CsvTokens;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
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
 * UA 特征表的行式真源。校验写在写入侧：特征可在运行时改、不依赖重启，启动校验覆盖不到；
 * 读侧（{@code UaFeatureSource}）遇到认不出的 key 只跳过并计数，是第二道保险。
 *
 * 整体替换（PUT）与路由规则、评分规则同语义：一次请求提交全量目标行，未提交的删除。
 * 但不允许清空某个维度：空表会让所有流量判 unknown。
 * 替换的次序（事务内重写 → 指纹比对 → 变了才广播）与评分规则共用 {@code DictStore}，
 * 广播通道也是同一条（语义是"判定依据变了，去重读字典"，载荷不带判别位）。
 */
@Component
public class UaFeatureService {

    private static final int MAX_ROWS = 32;
    private static final int MAX_TOKENS = 32;
    private static final String METRIC = "xsl_ua_feature_total";
    private static final String SELECT_ALL =
            "SELECT dim, seq, feature_key, tokens FROM " + UaFeatureContract.TABLE + " ORDER BY dim ASC, seq ASC";
    private static final String UPSERT =
            "INSERT INTO " + UaFeatureContract.TABLE + " (dim, seq, feature_key, tokens) VALUES (?, ?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE feature_key = VALUES(feature_key), tokens = VALUES(tokens)";

    private final JdbcTemplate base;
    private final DictStore store;

    /** 存在两个构造函数时，作为 @Component 的构造函数必须显式标 @Autowired。 */
    @Autowired
    public UaFeatureService(@Value("${XSL_MYSQL_HOST:127.0.0.1}") String host,
                            @Value("${XSL_MYSQL_PORT:3307}") int port,
                            @Value("${XSL_MYSQL_USER:root}") String user,
                            @Value("${XSL_MYSQL_PASSWORD:}") String password,
                            StringRedisTemplate redis,
                            MeterRegistry registry) {
        this(new JdbcTemplate(XslBase.open(host, port, user, password, "xsl-ua-feature-db")), redis, registry);
    }

    /** 测试/运维用：外部已经连好 xsl_base 时直接注入。 */
    UaFeatureService(JdbcTemplate base, StringRedisTemplate redis, MeterRegistry registry) {
        this.base = base;
        this.store = new DictStore(base, redis, registry, METRIC, "[ua]");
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

    /** 整体替换；changed 必须区分有无变化，避免无谓广播。 */
    public Map<String, Object> replaceAll(List<RowForm> forms) {
        List<RowForm> valid;
        try {
            valid = validate(forms);
        } catch (BizException e) {
            store.countRejected();
            throw e;
        }
        return store.replaceAll("features", UaFeatureService::fingerprint, tx -> write(tx, valid),
                this::list, valid.size());
    }

    /**
     * 先写后删：反过来若中途崩溃会留下空维度（全部判 unknown）；当前顺序最坏多留一行旧数据，读侧仍认得。
     * 整段在同一个事务里跑（{@code DictStore} 负责）。
     */
    private static void write(JdbcTemplate tx, List<RowForm> valid) {
        for (RowForm f : valid) {
            tx.update(UPSERT, f.dim(), f.seq(), f.key(), f.tokens());
        }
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
        tx.update(keep.toString(), args.toArray());
    }

    /** 校验：任一行非法就整批 400，库里一行不动。 */
    private List<RowForm> validate(List<RowForm> forms) {
        if (forms == null || forms.isEmpty()) {
            throw DictStore.invalid("特征表不能整体置空：空表＝所有流量都判成 unknown，动态路由会静默全走 default");
        }
        if (forms.size() > MAX_ROWS) {
            throw DictStore.invalid("一次最多提交 " + MAX_ROWS + " 行（两个维度各自按 seq 求值，行数不是拿来试错的）");
        }
        Set<String> seenSeq = new LinkedHashSet<>();
        Set<String> seenKey = new LinkedHashSet<>();
        Map<String, Integer> perDim = new LinkedHashMap<>();
        List<RowForm> out = new ArrayList<>();
        for (RowForm f : forms) {
            String dim = UaFeatureContract.dim(f.dim()).orElse(null);
            if (dim == null) {
                throw DictStore.invalid("dim '" + f.dim() + "' 不认识；可用值：" + String.join("|", UaFeatureContract.DIMS));
            }
            String key = f.key() == null ? "" : f.key().trim().toLowerCase(Locale.ROOT);
            if ("unknown".equals(key)) {
                throw DictStore.invalid("不允许把 key 配成 unknown：它是「全不命中」的兜底值，写进表等于把可识别的流量伪装成不可识别");
            }
            boolean known = dim.equals(UaFeatureContract.DIM_CONTAINER)
                    ? UaContainer.fromKey(key).isPresent() : UaDevice.fromKey(key).isPresent();
            if (!known) {
                throw DictStore.invalid(dim + " 的 key '" + f.key() + "' 不在词汇表里。可用值："
                        + vocabulary(dim)
                        + "。新增一个类别要同时动枚举与 route 条件值/统计取值三处（DESIGN 6.2），不是从这里加一行");
            }
            if (!seenKey.add(dim + ':' + key)) {
                throw DictStore.invalid(dim + " 的 key '" + key + "' 出现两次：同一个类别两份 token 时，谁先命中没人说得清（请并成一行）");
            }
            int seq = f.seq() == null ? -1 : f.seq();
            if (seq < 0 || seq > 9999) {
                throw DictStore.invalid(dim + '/' + key + " 的 seq 必须在 0–9999（同 dim 内升序求值，首个子串命中即定类）");
            }
            if (!seenSeq.add(dim + ':' + seq)) {
                throw DictStore.invalid(dim + " 的 seq " + seq + " 用了两次：顺序重了就只能靠数据库返回顺序决定命中哪条");
            }
            List<String> tokens = CsvTokens.lower(f.tokens());
            if (tokens.isEmpty()) {
                throw DictStore.invalid(dim + '/' + key + " 必须给出至少一个 token：一条没有 token 的特征永远匹配不上");
            }
            if (tokens.size() > MAX_TOKENS) {
                throw DictStore.invalid(dim + '/' + key + " 的 tokens 最多 " + MAX_TOKENS + " 段");
            }
            for (String t : tokens) {
                if (t.length() > 64) {
                    throw DictStore.invalid(dim + '/' + key + " 有一段 token 超过 64 字符");
                }
            }
            perDim.merge(dim, 1, Integer::sum);
            out.add(new RowForm(dim, seq, key, String.join(",", tokens)));
        }
        for (String dim : UaFeatureContract.DIMS) {
            if (!perDim.containsKey(dim)) {
                throw DictStore.invalid("提交的批次里没有 " + dim + " 维度的任何一行：那一边会被清空，"
                        + "所有流量在那个维度上都会判成 unknown（要停用某个类别，保留另一类即可）");
            }
        }
        return out;
    }

    /** 可用值里不含 unknown：它是兜底值，列出来等于诱导人把它抄进表。 */
    private static String vocabulary(String dim) {
        java.util.stream.Stream<String> keys = dim.equals(UaFeatureContract.DIM_CONTAINER)
                ? java.util.Arrays.stream(UaContainer.values()).map(UaContainer::key)
                : java.util.Arrays.stream(UaDevice.values()).map(UaDevice::key);
        return String.join("|", keys.filter(k -> !"unknown".equals(k)).toList());
    }

    private static String fingerprint(List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> r : rows) {
            sb.append(r.get("dim")).append('/').append(r.get("seq")).append('=')
                    .append(r.get("key")).append('[').append(r.get("tokens")).append("];");
        }
        return String.format("%08x", sb.toString().hashCode());
    }


    @PreDestroy
    void close() {
        DictStore.closeOwnPool(base);
    }

    /** 提交进来的形状。字段名走 snake_case（与全站请求体一致）：dim / seq / key / tokens。 */
    public record RowForm(String dim, Integer seq, String key, String tokens) {
    }
}
