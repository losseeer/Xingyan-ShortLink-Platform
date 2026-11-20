package com.xingyan.shortlink.jump.target;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 中间页渲染的转义面。
 *
 * <p>值得单独测：scheme_url 走的是管理面的形状校验（scheme:// 前缀加长度），里面允许出现引号和尖括号，
 * 之后一路原样进 script 标签。落地地址虽经归因拼接做过 URL-encode，scheme 却没有再过一道编码，
 * 只能在这里挡得住。
 */
class IntermediatePageTest {

    private static final String LANDING = "https://mock.ticketsales.test/dl?channel_id=ch-wx&xy_click_id=c1";

    @Test
    void appSchemePageCarriesSchemeFallbackAndTimeout() {
        var target = new Target(TargetKind.APP_SCHEME, null, "xyapp://open/order?id=9", null, null);
        String html = IntermediatePage.render(target, LANDING, target.schemeUrl(), null);
        assertTrue(html.contains("window.location.href='xyapp://open/order?id=9'"), html);
        assertTrue(html.contains("setTimeout(function(){if(!left){window.location.replace("), html);
        assertTrue(html.contains("2500"), html);
        // visibilitychange 只在页面真正隐藏时置位：切到别的标签再切回来不该取消 H5 兜底
        assertTrue(html.contains("visibilitychange',function(){if(document.hidden)mark();}"), html);
        // href 里的 & 要按 HTML 语境转义，否则属性会被截断
        assertTrue(html.contains("<a href=\"https://mock.ticketsales.test/dl?channel_id=ch-wx&amp;xy_click_id=c1\">"), html);
    }

    @Test
    void schemeContainingScriptCloseTagCannotEscapeTheString() {
        String evil = "xyapp://x';alert(1);//</script><b>";
        var target = new Target(TargetKind.APP_SCHEME, null, evil, null, null);
        String html = IntermediatePage.render(target, LANDING, evil, null);
        assertTrue(!html.contains("</script><b>"), "值里的 </script> 必须被转义掉");
        assertTrue(html.contains("\\x3c/script\\x3e"), html);
        assertTrue(html.contains("\\'"), "单引号必须转义，否则字符串被提前闭合");
        assertEquals(1, countOccurrences(html, "<script>"), "页面里只该有一个 script 块");
    }

    @Test
    void urlLinkPageAutoJumpsAndKeepsGuide() {
        var target = new Target(TargetKind.WX_URLLINK, LANDING, null, null, "/pages/order/detail?id=9");
        String html = IntermediatePage.render(target, LANDING, null, "https://wxaurl.cn/xsl-mock/0a1b2c3d");
        assertTrue(html.contains("window.location.replace('https://wxaurl.cn/xsl-mock/0a1b2c3d');"), html);
        assertTrue(html.contains("<a href=\""), "引导地址始终留在页面上");
    }

    @Test
    void missingUrlLinkDegradesToGuideOnly() {
        var target = new Target(TargetKind.WX_URLLINK, LANDING, null, null, "/pages/order/detail?id=9");
        String html = IntermediatePage.render(target, LANDING, null, null);
        assertTrue(!html.contains("<script>"), html);
        assertTrue(html.contains("小程序链接暂时取不到"), html);
    }

    @Test
    void intermediatePageHasNoScriptAtAll() {
        var target = new Target(TargetKind.INTERMEDIATE, LANDING, null, null, null);
        String html = IntermediatePage.render(target, LANDING, null, null);
        assertTrue(!html.contains("window.location"), html);
    }

    @Test
    void h5TargetIsNotAPage() {
        assertThrows(IllegalArgumentException.class,
                () -> IntermediatePage.render(Target.h5(LANDING), LANDING, null, null));
    }

    private static int countOccurrences(String haystack, String needle) {
        int i = 0;
        int n = 0;
        while ((i = haystack.indexOf(needle, i)) >= 0) {
            n++;
            i += needle.length();
        }
        return n;
    }
}
