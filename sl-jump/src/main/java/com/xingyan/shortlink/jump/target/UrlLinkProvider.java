package com.xingyan.shortlink.jump.target;

/**
 * 小程序 URL Link 生成的接口位。
 *
 * 当前只有本地 mock 实现，不接微信开放接口。真实实现要处理的凭据、有效期、频控重试、结果缓存
 * 都关在这个接口后面。
 */
public interface UrlLinkProvider {

    /**
     * @param pagePath   小程序页面路径（规则的 {@code scheme_url} 位）
     * @param landingUrl 已拼好归因参数的 H5 落地地址（真实实现里它会作为 URL Link 的目标）
     * @return 可直接跳转的 URL Link；{@code null}/空 = 取不到，中间页退化为展示引导
     */
    String create(String pagePath, String landingUrl);
}
