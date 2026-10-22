package com.xingyan.shortlink.common.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 逗号分隔串的读法：去空白、转小写、丢空段。字典的匹配值与 token 列都按这一条口径拆。 */
public final class CsvTokens {

    private CsvTokens() {
    }

    public static List<String> lower(String csv) {
        List<String> out = new ArrayList<>();
        for (String raw : (csv == null ? "" : csv).split(",")) {
            String v = raw.trim().toLowerCase(Locale.ROOT);
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
        return out;
    }
}
