package com.xingyan.shortlink.common.event;

/**
 * 点击事件契约：按 SNAKE_CASE 序列化为 Kafka 消息体，字段与 {@code click_event} 表列一一对应。
 * {@code eventId} 是幂等键，ClickHouse ReplacingMergeTree 依它去重。
 *
 * <p>{@code deviceType}（容器）与 {@code os}（设备大类）识别不出时填 {@code unknown}，
 * 空串只表示该列未写入，两者在看板上的含义不同。
 */
public class ClickEvent {

    private String eventId;
    private String shortCode;
    /** 对账键：跳转 URL 上的 {@code xy_click_id}；被频控拦下的点击没有它，留空串 */
    private String clickId;
    /** epoch 秒，写 ClickHouse 时格式化为 DateTime */
    private long clickTime;
    private String ipHash;
    private String userAgent;
    private String referer;
    private String deviceType;
    private String os;
    private String province;
    private String city;
    private String channelId;
    private String campaignId;
    private String promoterId;
    private String traceId;
    /** JSON 对象串，存 utm_* 透传参数对 */
    private String utmParams;
    private int riskScore;
    private int isBot;
    /** 事实位图，位序对应 {@code RiskRuleType.bit}：bit0 频控拦截、bit1 UA 自动化特征、bit2 Referer 缺失、bit3 命中 IDC 段 */
    private int riskFlags;
    /** 判定所依据的快照短哈希（UA 特征 + 已启用规则），用于区分特征或规则变更 */
    private String featureVersion;
    private long tenantId;

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }
    public String getShortCode() { return shortCode; }
    public void setShortCode(String shortCode) { this.shortCode = shortCode; }
    public String getClickId() { return clickId; }
    public void setClickId(String clickId) { this.clickId = clickId; }
    public long getClickTime() { return clickTime; }
    public void setClickTime(long clickTime) { this.clickTime = clickTime; }
    public String getIpHash() { return ipHash; }
    public void setIpHash(String ipHash) { this.ipHash = ipHash; }
    public String getUserAgent() { return userAgent; }
    public void setUserAgent(String userAgent) { this.userAgent = userAgent; }
    public String getReferer() { return referer; }
    public void setReferer(String referer) { this.referer = referer; }
    public String getDeviceType() { return deviceType; }
    public void setDeviceType(String deviceType) { this.deviceType = deviceType; }
    public String getOs() { return os; }
    public void setOs(String os) { this.os = os; }
    public String getProvince() { return province; }
    public void setProvince(String province) { this.province = province; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getChannelId() { return channelId; }
    public void setChannelId(String channelId) { this.channelId = channelId; }
    public String getCampaignId() { return campaignId; }
    public void setCampaignId(String campaignId) { this.campaignId = campaignId; }
    public String getPromoterId() { return promoterId; }
    public void setPromoterId(String promoterId) { this.promoterId = promoterId; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
    public String getUtmParams() { return utmParams; }
    public void setUtmParams(String utmParams) { this.utmParams = utmParams; }
    public int getRiskScore() { return riskScore; }
    public void setRiskScore(int riskScore) { this.riskScore = riskScore; }
    public int getIsBot() { return isBot; }
    public void setIsBot(int isBot) { this.isBot = isBot; }
    public int getRiskFlags() { return riskFlags; }
    public void setRiskFlags(int riskFlags) { this.riskFlags = riskFlags; }
    public String getFeatureVersion() { return featureVersion; }
    public void setFeatureVersion(String featureVersion) { this.featureVersion = featureVersion; }
    public long getTenantId() { return tenantId; }
    public void setTenantId(long tenantId) { this.tenantId = tenantId; }
}
