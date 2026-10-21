package com.xingyan.shortlink.common.route;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * UA 分类器，特征表由 {@code xsl.jump.ua.*} 配置加载。
 *
 * <p>容器（{@link UaContainer}）与设备（{@link UaDevice}）是两条独立判定，各自按声明顺序取首个
 * 子串命中：微信里的 iPhone 要同时给出 {@code wechat} 和 {@code ios}，不能合成一个枚举。
 *
 * <p>构造时校验整表（key 在词汇表内、token 非空、key 不重复），配错直接启动失败。
 */
public final class UaClassifier {

    private record Rule(String key, List<String> tokens) {
    }

    private final List<Rule> containers;
    private final List<Rule> devices;
    /** 编译后特征表的短哈希，构造时算一次，跳转路径不再重复哈希。 */
    private final String fingerprint;

    public UaClassifier(List<UaFeature> containers, List<UaFeature> devices) {
        this.containers = compile(containers, "xsl.jump.ua.containers", UaContainer::fromKey);
        this.devices = compile(devices, "xsl.jump.ua.devices", UaDevice::fromKey);
        this.fingerprint = fingerprintOf(this.containers, this.devices);
    }

    /**
     * 特征表指纹（8 位十六进制），写入 {@code click_event.feature_version}，
     * 让特征变更在数据上与未变更可区分。
     */
    public String fingerprint() {
        return fingerprint;
    }

    private static String fingerprintOf(List<Rule> rulesA, List<Rule> rulesB) {
        StringBuilder sb = new StringBuilder();
        for (List<Rule> rs : List.of(rulesA, rulesB)) {
            for (Rule r : rs) {
                sb.append(r.key()).append('=').append(String.join(",", r.tokens())).append(';');
            }
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不在的 JVM 跑不了本项目", e);
        }
    }

    /** 容器判定：全不命中返回 {@link UaContainer#UNKNOWN}。 */
    public UaContainer container(String userAgent) {
        return containerOf(normalize(userAgent));
    }

    public UaDevice device(String userAgent) {
        return deviceOf(normalize(userAgent));
    }

    /** 跳转路径上的入口：UA 只转一次小写、只走两遍表。 */
    public Profile classify(String userAgent) {
        String ua = normalize(userAgent);
        return new Profile(containerOf(ua), deviceOf(ua));
    }

    /** 一次 UA 的两条判定结果。 */
    public record Profile(UaContainer container, UaDevice device) {
    }

    private UaContainer containerOf(String ua) {
        return firstMatch(containers, ua).map(this::toContainer).orElse(UaContainer.UNKNOWN);
    }

    private UaDevice deviceOf(String ua) {
        return firstMatch(devices, ua).map(this::toDevice).orElse(UaDevice.UNKNOWN);
    }

    private static Optional<String> firstMatch(List<Rule> rules, String ua) {
        if (ua.isEmpty()) {
            return Optional.empty();
        }
        for (Rule rule : rules) {
            for (String token : rule.tokens()) {
                if (ua.contains(token)) {
                    return Optional.of(rule.key());
                }
            }
        }
        return Optional.empty();
    }

    private UaContainer toContainer(String key) {
        return UaContainer.fromKey(key).orElse(UaContainer.UNKNOWN);
    }

    private UaDevice toDevice(String key) {
        return UaDevice.fromKey(key).orElse(UaDevice.UNKNOWN);
    }

    private static String normalize(String userAgent) {
        return userAgent == null ? "" : userAgent.toLowerCase(Locale.ROOT);
    }

    @FunctionalInterface
    private interface Lookup {
        Optional<? extends Enum<?>> resolve(String key);
    }

    private static List<Rule> compile(List<UaFeature> features, String path, Lookup lookup) {
        if (features == null || features.isEmpty()) {
            throw new IllegalArgumentException(path + " 不能为空：一条特征都没有＝所有流量都判为 unknown");
        }
        Set<String> seen = new LinkedHashSet<>();
        List<Rule> rules = new ArrayList<>(features.size());
        for (UaFeature f : features) {
            String key = f.key() == null ? "" : f.key().trim().toLowerCase(Locale.ROOT);
            if (key.isEmpty()) {
                throw new IllegalArgumentException(path + " 有条目缺 key");
            }
            if ("unknown".equals(key)) {
                // unknown 是全不命中的兜底结果，不该由表来指定：那会把可识别流量判成不可识别
                throw new IllegalArgumentException(path + " 不允许把 key 配成 unknown（它是兜底值，不是特征）");
            }
            if (lookup.resolve(key).isEmpty()) {
                throw new IllegalArgumentException(path + " 的 key '" + f.key() + "' 不在词汇表里（改 UA 串请动 tokens，"
                        + "新增类别要同时动枚举与 route 条件/统计取值三处，见 DESIGN 4.2）");
            }
            if (!seen.add(key)) {
                throw new IllegalArgumentException(path + " 里 key '" + key + "' 出现两次（谁生效由顺序决定，等于埋雷）");
            }
            List<String> tokens = new ArrayList<>();
            for (String t : f.tokens() == null ? List.<String>of() : f.tokens()) {
                if (t != null && !t.isBlank()) {
                    tokens.add(t.trim().toLowerCase(Locale.ROOT));
                }
            }
            if (tokens.isEmpty()) {
                throw new IllegalArgumentException(path + " 的 '" + key + "' 没有任何 token：这条永远不会命中");
            }
            rules.add(new Rule(key, List.copyOf(tokens)));
        }
        return List.copyOf(rules);
    }
}
