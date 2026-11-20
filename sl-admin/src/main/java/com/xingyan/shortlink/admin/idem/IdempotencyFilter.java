package com.xingyan.shortlink.admin.idem;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.common.api.ApiResponse;
import com.xingyan.shortlink.common.error.ErrorCode;
import com.xingyan.shortlink.common.hash.ContentDigest;
import com.xingyan.shortlink.common.redis.RedisLockContract;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadFactory;

/**
 * Idempotency-Key 中间件：POST /api/** 带该头时，同一把 key 只执行一次，之后重放首次的响应。
 *
 * 先占键再执行：两个并发重试若都"查缓存→没命中→各自执行"，就会各建一条链接——那正是这个中间件要防的
 * 形态（客户端超时重试天然重叠）。抢不到键又拿到执行中标记时返回 409，让调用方稍后再问；
 * 执行中标记基础 TTL 2 分钟，但执行期间由看门狗按 TTL/3 续期：既让超过 2 分钟的慢请求不会因占位过期
 * 被第二个同 key 请求抢跑、重复执行 chain，又保证进程被 kill -9 后看门狗停摆、标记仍会在 2 分钟内过期重新可用。
 * 写结果走 Lua 比较：只有值仍是本次 token 才覆盖，杜绝过期后旧请求覆盖新请求的状态。
 * 缓存里带请求指纹（方法 + 路径 + 请求体）：同一把 key 换了内容不该静默拿到第一次的结果。
 * 非 2xx 不缓存并释放键，所以失败的那次可以原地重试。
 */
@Component
@Order(10)
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String HEADER = "Idempotency-Key";
    static final Duration TTL = Duration.ofHours(24);
    /** 执行中标记只活到请求上限，不跟着结果活 24h：进程被 kill -9 时这把 key 不该被锁一整天。 */
    static final Duration IN_PROGRESS_TTL = Duration.ofMinutes(2);
    /** 标记前缀，后面接本次请求的随机标识。 */
    static final String IN_PROGRESS = "in-progress:";
    /** 看门狗续期间隔：TTL 的三分之一，保证任意时刻距上次续期不超过 2/3 TTL，不会提前过期。 */
    static final Duration RENEW_INTERVAL = IN_PROGRESS_TTL.dividedBy(3);

    private static final RedisScript<Long> RELEASE_PENDING =
            new DefaultRedisScript<>(RedisLockContract.RELEASE_LUA, Long.class);
    private static final RedisScript<Long> REPLACE_IF_CURRENT =
            new DefaultRedisScript<>(RedisLockContract.REPLACE_IF_CURRENT_LUA, Long.class);
    private static final RedisScript<Long> RENEW =
            new DefaultRedisScript<>(RedisLockContract.RENEW_LUA, Long.class);

    /** 守护线程：看门狗只做 Redis 续期，不该阻止 JVM 退出，也不需要为每请求新建线程。 */
    private static final ScheduledExecutorService RENEW_POOL = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "idem-renew");
        t.setDaemon(true);
        return t;
    });

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public IdempotencyFilter(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(HEADER);
        if (!"POST".equalsIgnoreCase(request.getMethod()) || key == null || key.isBlank()
                || !request.getRequestURI().startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }
        String tenant = request.getHeader("X-Tenant-Id");
        String redisKey = "sl:idem:" + (tenant == null ? "anon" : tenant) + ":" + key;

        String existing = redis.opsForValue().get(redisKey);
        if (existing == null) {
            // 标记里带上本次的随机标识：释放时只删自己那把，否则本次超过 IN_PROGRESS_TTL 之后
            // 另一个请求重新占位，就会被这里的 delete 解掉
            String token = IN_PROGRESS + UUID.randomUUID();
            if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(redisKey, token, IN_PROGRESS_TTL))) {
                executeOnce(request, response, chain, redisKey, token);
                return;
            }
            existing = redis.opsForValue().get(redisKey);        // 抢输的一瞬，对方可能刚写下结果
        }
        replayOrConflict(existing, request, response);
    }

    private void executeOnce(HttpServletRequest request, HttpServletResponse response, FilterChain chain,
                             String redisKey, String token) throws ServletException, IOException {
        ContentCachingRequestWrapper counted = new ContentCachingRequestWrapper(request);
        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        // 看门狗：执行期间按 TTL/3 续期 token。慢请求不再因 2 分钟到期被第二个请求抢跑重复执行；
        // kill -9 时看门狗随进程停摆，标记仍在基础 TTL 后过期。finally 一律取消，不留悬挂任务。
        ScheduledFuture<?> renewal = RENEW_POOL.scheduleAtFixedRate(
                () -> renew(redisKey, token),
                RENEW_INTERVAL.toMillis(), RENEW_INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
        try {
            try {
                chain.doFilter(counted, wrapped);
            } catch (ServletException | IOException | RuntimeException e) {
                releasePending(redisKey, token);                 // 没跑完就还钥匙，否则这把 key 要到 TTL 才重新可用
                throw e;
            }
            if (wrapped.getStatus() >= 200 && wrapped.getStatus() < 300) {
                // 只有值仍是本次 token 才写结果：占位若已易主，旧请求不能覆盖新请求缓存的成功响应。
                redis.execute(REPLACE_IF_CURRENT, List.of(redisKey),
                        token, encode(wrapped, counted), String.valueOf(TTL.toSeconds()));
            } else {
                releasePending(redisKey, token);
            }
        } finally {
            renewal.cancel(false);
        }
        wrapped.copyBodyToResponse();
    }

    /** 看门狗单次续期；值已不是自己的（占位易主或已写结果）就不再续，任务由调用方取消。 */
    private void renew(String redisKey, String token) {
        try {
            redis.execute(RENEW, List.of(redisKey), token, String.valueOf(IN_PROGRESS_TTL.toSeconds()));
        } catch (RuntimeException ignored) {
            // 续期失败不打断正在执行的请求：Redis 短暂不可用时占位最坏退到基础 TTL 后释放，
            // 由幂等语义（失败可重试）兜底，而不是让一次成功的请求 500。
        }
    }

    private void conflict(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.CONFLICT.value());
        error(response, ErrorCode.VALIDATION_FAILED, "同一 Idempotency-Key 的另一个请求还在执行，稍后重试");
    }

    /** 值仍是本次的执行中标记才删。 */
    private void releasePending(String redisKey, String token) {
        redis.execute(RELEASE_PENDING, List.of(redisKey), token);
    }

    private void replayOrConflict(String existing, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (existing == null || existing.startsWith(IN_PROGRESS)) {
            conflict(response);
            return;
        }
        JsonNode node;
        try {
            node = mapper.readTree(existing);
        } catch (JsonProcessingException e) {
            // 值不是本版本写下的结果（旧进程留下的 in-progress 标记就是这种）：按冲突返回，不要抛成 500
            conflict(response);
            return;
        }
        // 指纹按同一套算法现算：这条路上没人把请求体交给下游，所以可以直接整份读走。
        // 空指纹表示"不绑定"（端点不读体，或条目写在本改动之前），跳过比较，否则正常重试会被判成换内容。
        String bound = node.path("fingerprint").asText("");
        if (!bound.isEmpty() && !bound.equals(fingerprint(request.getMethod(), request.getRequestURI(),
                request.getInputStream().readAllBytes()))) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            error(response, ErrorCode.VALIDATION_FAILED, "同一 Idempotency-Key 提交了不同内容");
            return;
        }
        response.setStatus(node.get("status").asInt());
        response.setContentType(node.get("contentType").asText());
        response.getOutputStream().write(node.get("body").asText().getBytes(StandardCharsets.UTF_8));
    }

    private String encode(ContentCachingResponseWrapper wrapped, ContentCachingRequestWrapper counted)
            throws IOException {
        byte[] body = counted.getContentAsByteArray();
        var node = mapper.createObjectNode();
        // 处理器没读请求体（ping 那类端点）时缓存里是空的，这时不绑指纹：拿空体算出的指纹去比整份正文，
        // 会把原样重试判成"换了内容"。读过体的端点（创建链接）照绑。
        node.put("fingerprint", body.length == 0 && counted.getContentLengthLong() > 0 ? ""
                : fingerprint(counted.getMethod(), counted.getRequestURI(), body));
        node.put("status", wrapped.getStatus());
        node.put("contentType", wrapped.getContentType() == null ? MediaType.APPLICATION_JSON_VALUE : wrapped.getContentType());
        node.put("body", new String(wrapped.getContentAsByteArray(), StandardCharsets.UTF_8));
        return mapper.writeValueAsString(node);
    }

    /**
     * 方法 + 路径 + 请求体的指纹。执行那条路只能拿到下游实际读过的字节，
     * 读不到的情况（端点根本不读体）按"不绑定"写空串，重放时跳过比较。
     */
    private static String fingerprint(String method, String uri, byte[] body) {
        return ContentDigest.sha256Hex(method + ' ' + uri + ' ' + new String(body, StandardCharsets.UTF_8));
    }

    private void error(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(mapper.writeValueAsBytes(ApiResponse.error(code, message)));
    }
}
