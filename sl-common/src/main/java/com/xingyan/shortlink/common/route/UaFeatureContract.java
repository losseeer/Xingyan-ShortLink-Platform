package com.xingyan.shortlink.common.route;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * UA 特征表在库里的形状（DESIGN 6.2，M4-05）。写侧（sl-admin 的整批校验）与读侧（sl-jump 的编译快照）
 * 共用这一份常量：两张脸各写一遍表名和维度串，改表时就有一侧会安静地读到空表。
 */
public final class UaFeatureContract {

    /** {@code xsl_base.ua_feature} 的表名（数据源已连到 xsl_base，所以 SQL 里不带库名）。 */
    public static final String TABLE = "ua_feature";

    public static final String DIM_CONTAINER = "container";
    public static final String DIM_DEVICE = "device";

    /** 只有两个维度：容器与设备是两次独立判定，加第三个维度要同时动 {@code UaClassifier} 与事件列。 */
    public static final List<String> DIMS = List.of(DIM_CONTAINER, DIM_DEVICE);

    private UaFeatureContract() {
    }

    /** 维度串按小写收口：库里存的是 {@code utf8mb4_bin}，大小写不同的两行会各自成一条独立特征。 */
    public static Optional<String> dim(String raw) {
        String v = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return DIMS.stream().filter(d -> d.equals(v)).findFirst();
    }
}
