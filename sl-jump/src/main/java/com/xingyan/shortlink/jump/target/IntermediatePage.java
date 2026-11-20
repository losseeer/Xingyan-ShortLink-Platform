package com.xingyan.shortlink.jump.target;

/**
 * 中间页渲染（客户端唤起的二级降级）。
 *
 * 每个值都按它落入的语境转义：URL 进 {@code href} 按 HTML 属性转义，进 {@code <script>} 按 JS
 * 字符串转义。管理面校验的是形状（https、域名白名单），{@code utm_*} 仍用户可控，拼进脚本就是注入面。
 *
 * 页面一律 {@code Cache-Control: no-store}：页里带着本次点击的 {@code xy_click_id}，缓存会把 A 的
 * click_id 发给 B，归因作废。
 */
public final class IntermediatePage {

    /** 唤起判定窗口：2.5s 内没有页面切换迹象就认为没装上。 */
    private static final int SCHEME_TIMEOUT_MS = 2500;

    private IntermediatePage() {
    }

    /**
     * @param landing 已拼好归因参数的 H5 落地地址（页面里唯一的 H5 出口）
     * @param scheme  app_scheme 的 scheme://…（原样，不带归因）
     * @param urlLink wx_urllink 取到的小程序链接，null 表示取不到
     */
    public static String render(Target target, String landing, String scheme, String urlLink) {
        return switch (target.kind()) {
            case APP_SCHEME -> page("正在打开星演 App…", "没自动跳转？", link(landing, "用浏览器继续购票"),
                    "var landing=" + js(landing) + ";"
                            + "var left=false;"
                            + "function mark(){left=true;}"
                            // visibilitychange 在标签页切回、页面重新可见时也会触发；只有真正隐藏才算离开，
                            // 否则 App 没唤起、用户只是切了一下标签页，2.5s 后 H5 兜底就不执行，卡在中间页。
                            + "document.addEventListener('visibilitychange',function(){if(document.hidden)mark();});"
                            + "window.addEventListener('pagehide',mark);"
                            + "window.location.href=" + js(scheme) + ";"
                            + "setTimeout(function(){if(!left){window.location.replace(landing);}},"
                            + SCHEME_TIMEOUT_MS + ");");
            case WX_URLLINK -> urlLink == null
                    ? page("小程序链接暂时取不到", "可以直接用浏览器继续，票种规则一致。",
                    link(landing, "用浏览器继续购票"), null)
                    : page("正在打开微信小程序…", "没自动跳转？", link(landing, "用浏览器继续购票"),
                    "window.location.replace(" + js(urlLink) + ");");
            case INTERMEDIATE -> page("购票前请确认票种规则", "本页不会自动跳转。",
                    link(landing, "确认并继续购票"), null);
            case H5 -> throw new IllegalArgumentException("h5 目标不该渲染中间页：它直接 302");
        };
    }

    private static String page(String title, String hint, String cta, String bodyScript) {
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + html(title) + "</title>"
                + "<style>body{font-family:system-ui,-apple-system,sans-serif;margin:0;padding:24vh 24px;"
                + "text-align:center;color:#233}a{display:inline-block;margin-top:18px;padding:12px 22px;"
                + "border-radius:22px;background:#2f6fed;color:#fff;text-decoration:none}"
                + "p{color:#677}</style></head><body>"
                + "<h2>" + html(title) + "</h2><p>" + html(hint) + "</p>" + cta
                + (bodyScript == null ? "" : "<script>" + bodyScript + "</script>")
                + "</body></html>";
    }

    private static String link(String url, String text) {
        return "<a href=\"" + html(url) + "\">" + html(text) + "</a>";
    }

    /** HTML 属性／文本语境转义。 */
    static String html(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * JS 字符串字面量转义（含首尾引号）。{@code <}／{@code >} 额外转成 {@code \x3c}／{@code \x3e}：
     * 不然值里出现 {@code </script>} 就会提前结束脚本块，后半段变成页面文本。
     */
    static String js(String raw) {
        if (raw == null) {
            return "''";
        }
        StringBuilder out = new StringBuilder(raw.length() + 16);
        out.append('\'');
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\'' -> out.append("\\'");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '<' -> out.append("\\x3c");
                case '>' -> out.append("\\x3e");
                case '\u2028' -> out.append("\\u2028");
                case '\u2029' -> out.append("\\u2029");
                default -> out.append(c);
            }
        }
        return out.append('\'').toString();
    }
}
