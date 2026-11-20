package com.xingyan.shortlink.common.util;

/**
 * 基础字符串判定，零依赖。
 *
 * <p>此前 isBlank/notBlank/nullToEmpty 在 6 个模块里各有私有副本（还有 nz/orEmpty 两种别名），
 * 同一语义三种叫法、13 处重复实现。空值口径若要调整（比如把空白视为合法），逐处改必漏一处，
 * 造成模块间行为不一致。收在这里单点维护，各模块静态导入使用。
 */
public final class Strings {

    public static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    public static boolean notBlank(String s) {
        return !isBlank(s);
    }

    public static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private Strings() {
    }
}
