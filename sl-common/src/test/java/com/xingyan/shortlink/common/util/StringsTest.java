package com.xingyan.shortlink.common.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 钉住收口后的空值口径：13 处私有副本曾各写各的，这里统一定义 "null/空白" 的语义。 */
class StringsTest {

    @Test
    void blankCoversNullEmptyAndWhitespace() {
        assertTrue(Strings.isBlank(null));
        assertTrue(Strings.isBlank(""));
        assertTrue(Strings.isBlank("  \t\n"));
        assertFalse(Strings.isBlank("a"));
        assertFalse(Strings.isBlank(" a "));
    }

    @Test
    void notBlankIsExactComplement() {
        for (String s : new String[]{null, "", " ", "\t", "x"}) {
            assertEquals(!Strings.isBlank(s), Strings.notBlank(s));
        }
    }

    @Test
    void nullToEmptyOnlyMapsNull() {
        assertEquals("", Strings.nullToEmpty(null));
        assertEquals("", Strings.nullToEmpty(""));
        assertEquals("  ", Strings.nullToEmpty("  "));
        assertEquals("x", Strings.nullToEmpty("x"));
    }
}
