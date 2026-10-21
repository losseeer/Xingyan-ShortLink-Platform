package com.xingyan.shortlink.common.route;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * UA 特征表的库内形状：写侧 sl-admin 与读侧 sl-jump 共用这份表名与维度常量，
 * 各写一遍的话改表时总有一侧读到空表。
 */
public final class UaFeatureContract {

    /** {@code xsl_base.ua_feature} 的表名；数据源已连到 xsl_base，SQL 里不带库名。 */
    public static final String TABLE = "ua_feature";

    public static final String DIM_CONTAINER = "container";
    public static final String DIM_DEVICE = "device";

    /** 只有容器与设备两个维度；加第三个要同时改 {@code UaClassifier} 与事件列。 */
    public static final List<String> DIMS = List.of(DIM_CONTAINER, DIM_DEVICE);

    private UaFeatureContract() {
    }

    /** 维度串按小写收口：列是 {@code utf8mb4_bin}，大小写不同的两行会各自成为一条独立特征。 */
    public static Optional<String> dim(String raw) {
        String v = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return DIMS.stream().filter(d -> d.equals(v)).findFirst();
    }
}
