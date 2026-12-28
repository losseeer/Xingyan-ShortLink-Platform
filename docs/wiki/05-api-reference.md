# 05 · 接口参考

> 本文回答：有哪些接口、怎么鉴权、请求/响应长什么样、错误码是什么。
> 契约的权威来源是代码注解与 [DESIGN.md](../DESIGN.md) §7；本文按代码现状（M5）整理。

---

## 1. 总览

| 面 | 入口 | 鉴权 | 说明 |
|---|---|---|---|
| 数据面 | `GET /s/{code}`、`GET /{code}` | 无 | 302 / 200 中间页 / 4xx |
| 管理面 | `/api/v1/**` → gateway | HMAC 四头 | 签发、查询、更新、规则替换、探针 |
| 统计面 | `/api/v1/stats/**` → consumer | **无**（只读聚合数字） | 看板数据源，nginx 最长前缀优先 |
| 内部面 | `/internal/**`（admin / consumer） | 无（仅本机运维） | outbox 重放、规则与特征整体替换、回传触发 |
| 外部平台 | `/mock/**`（sl-mock :8050） | 回传需 HMAC；订单不鉴权 | 扮演宣发平台 |

端口：gateway 8010（宿主 8110）、admin 8030、jump 8020（第二实例 8022）、consumer 8040、mock 8050、nginx 80/443/8081。

---

## 2. 鉴权约定（管理面）

四个头缺一不可：

| 头 | 内容 |
|---|---|
| `X-Api-Key` | api_key（当前同时是 HMAC 密钥） |
| `X-Timestamp` | 毫秒时间戳，窗口 ±5 分钟 |
| `X-Nonce` | 随机串，Redis `SETNX` 10 分钟防重放 |
| `X-Signature` | HMAC-SHA256(规范化串)，编码见 `HmacSigner` |

gateway 校验通过后查 Redis Hash `sl:tenant:api` 得到租户，注入 `X-Tenant-Id` 转发 admin；
admin 侧缺 `X-Tenant-Id` 或格式非法一律 `401 SL-4010`（提示"必须经网关鉴权"）。
规范化串的构造以 [HmacSigner](../../sl-common/src/main/java/com/xingyan/shortlink/common/security/HmacSigner.java) 为准，
验收脚本 [accept-m1-04.sh](../../scripts/accept-m1-04.sh) 有可跑的签名样例。

---

## 3. 数据面

### `GET /s/{code}` 与 `GET /{code}`

响应形态由决策链决定：

| 结果 | 状态 | 说明 |
|---|---|---|
| 正常 302 | 302 | `Location` 为拼接归因参数后的目标 URL |
| 中间页 | 200 | 仅在规则 `target_type` 为 `app_scheme` / `wx_urllink` / `intermediate` 时；一律 `Cache-Control: no-store` |
| 频控 | 429 | 带 `Retry-After`；事件仍入库，`risk_flags` 置 bit0 |
| 停用/封禁 | 403 | 文案「短链已停用或被封禁」 |
| 过期/超配额 | 410 | 文案「短链已过期」/「短链访问次数已达上限」（后者同时置 bit4） |
| 不存在 | 404 | 文案「短链不存在或已删除」 |

数据面这几个 4xx 一律是极简 HTML 落地页（`JumpController.landingPage`，只回状态码与文案），**不带 `SL-xxxx` 错误码**——错误码只出现在管理面/统计面的 JSON 信封里。

归因拼接规则：白名单参数（`utm_source` 等）透传、`xy_click_id` 插入、非白名单参数丢弃，插在 `#fragment` 之前；
逐字符行为由 [accept-m1-07.sh](../../scripts/accept-m1-07.sh) 与 `accept-m2-35.sh` 断言。

---

## 4. 管理面

### `POST /api/v1/links` · 创建

```json
{
  "origin_url": "https://mock.ticketsales.test/show/1",
  "channel_id": "douyin",
  "campaign_id": "c-2026-10",
  "promoter_id": "p-01",
  "short_code": null,
  "expire_time": null,
  "access_limit": 10000,
  "redirect_type": 1,
  "rate_limit_per_minute": 60,
  "rules": []
}
```

响应 `data`：`id`、`short_code`、`short_url`、`origin_url`、`tenant_id`、归因三字段、`expire_time`、
`access_limit`、`rate_limit_per_minute`、编译后的 `rules`、`status`。

主要失败：准入拒绝 `400 SL-4001`；字段非法 `400 SL-4002`；自定义码冲突 `409 SL-4090`；未带租户头 `401 SL-4010`。
带 `Idempotency-Key` 头时，24h 内同 key 重复提交回放首次响应。

### `GET /api/v1/links/{code}` · 详情

返回 `short_link` 主要字段 + `short_url` + 从 `route_rule` 加载的 `rules`；跨租户 `403 SL-4031`。

### `PATCH /api/v1/links/{code}` · 更新

只允许 `access_limit`、`status`、`rate_limit_per_minute`；返回新的 `route_version`。
并发写同一条码时最多重算 8 次，仍冲突返回 `409 SL-4091`。

### `PUT /api/v1/links/{code}/rules` · 规则整体替换

```json
{ "rules": [ { "priority": 10, "condition_type": "ua_container", "condition_op": "eq",
               "condition_value": "wechat", "target_type": "h5",
               "target_url": "https://…", "scheme_url": null, "fallback_url": null } ] }
```

`rules: []` 表示清空规则（回到直 302 到 `origin_url`）。非法规则 400 且不占短码；`PATCH` 元数据不会清空规则。

### `GET|POST /api/v1/ping` · 鉴权探针

回显 `tenant_id`、`request_id`，用于验证签名链路。

### 内部接口（不过 gateway）

| 接口 | 作用 |
|---|---|
| `POST /internal/outbox/replay?short_code=&includeDead=` | 立即跑一轮 outbox 补偿，可定点修 |
| `GET|PUT /internal/risk/rules` | 行为评分规则：整体替换语义 |
| `GET|PUT /internal/ua/features` | UA 特征：整体替换语义，不允许清空某个 `dim` |
| `POST /internal/attribution/push`（consumer:8040） | 立即触发一轮归因回传 |

---

## 5. 统计接口（consumer，只读）

公共参数：`from`/`to`（左闭右开，缺省最近 24h；`yyyy-MM-dd HH:mm[:ss]` 或 ISO 形式，服务端解析后重新格式化才拼 SQL）、
`granularity`（`minute`/`hour`/`day`，缺省自动选择）。窗口上限 **8 天**，超出 400；`limit` 默认 20、最大 200。

| 接口 | 内容 |
|---|---|
| `GET /api/v1/stats/links/{code}` | 单链接汇总 + 时间序列 |
| `GET /api/v1/stats/tenants/{tenantId}/links` | 该租户在窗口内有点击的短码列表及四项计数（支持 `limit`/`offset`） |
| `GET /api/v1/stats/tenants/{tenantId}/timeseries` | 租户时间序列（看板双指标用） |
| `GET /api/v1/stats/tenants/{tenantId}/channels` | 渠道维度分布（点击 / 有效 / 频控拦截） |
| `GET /api/v1/stats/campaigns/{campaignId}` | 活动维度趋势（转化档位当前 `available=false`） |

口径：

- 全部读 `click_event FINAL`（明细），不读 `click_stat_minute`——聚合表没有"被频控拦下"这一档。
- `valid_pv` 同时排除 bit0（频控）与 bit4（配额耗尽）；`bot_pv` 按 `is_bot`；一条既被拦又判 bot 的点击会同时计入两档，
  因此 `valid + blocked + bot >= pv` 是正常现象。
- 分类只读 `risk_flags` 的位，不读 `risk_score`（分数会随规则分值静默换含义）。
- 失败是 `503` + `SL-5000` 错误信封，而不是空数据（避免"后端挂了"看起来像"没人点"）。

---

## 6. mock 外部平台（:8050）

### `POST /mock/attribution/batches`（HMAC）

```json
{
  "batch_id": "xsl-1001-202610151000-202610151005-3f9a1c2b7d",
  "tenant_id": 1001,
  "from": "2026-10-15 10:00:00",
  "to": "2026-10-15 10:05:00",
  "checksum": "sha1(规范化 items)",
  "items": [ { "campaign_id": "c1", "channel_id": "douyin", "minute": "2026-10-15 10:00:00",
               "pv": 120, "uv": 98, "valid_pv": 115, "bot_pv": 5 } ]
}
```

服务端**重算** `checksum` 与 `batch_id`（不信发送端声明）：不符 400 且不入台账；`batch_id` 已存在时只加
`times_received`；同桶迟到变全的新版是覆盖。租户与 api key 不一致 `403 SL-4031`。

`GET /mock/attribution/batches`、`GET /mock/attribution/stats?from=&to=&campaign_id=` 为只读核对入口。

### `POST /mock/orders`（不鉴权）

```json
{ "order_id": "o-1001", "click_id": "c1728…", "channel_id": "douyin",
  "campaign_id": "c1", "promoter_id": "p-01" }
```

`order_id` 是幂等键：重复提交只加 `times_submitted`；`GET /mock/orders?campaign_id=&click_id=` 供对账。

---

## 7. 错误码表

| code | 枚举 | 含义 | HTTP |
|---|---|---|---|
| `SL-4001` | `URL_NOT_ALLOWED` | origin/target 未通过准入 | 400 |
| `SL-4002` | `VALIDATION_FAILED` | 字段校验失败 | 400 |
| `SL-4010` | `SIGN_INVALID` | 签名无效/重放/缺租户头 | 401 |
| `SL-4030` | `LINK_FORBIDDEN` | 链接停用或封禁 | 403 |
| `SL-4031` | `TENANT_MISMATCH` | 越权（租户不匹配） | 403 |
| `SL-4040` | `LINK_NOT_FOUND` | 短码不存在 | 404 |
| `SL-4090` | `SHORT_CODE_TAKEN` | 自定义短码已占用 | 409 |
| `SL-4091` | `CONCURRENT_WRITE` | 同码并发写冲突 | 409 |
| `SL-4101` | `LINK_EXPIRED` | 过期或配额耗尽 | 410 |
| `SL-4290` | `TENANT_QUOTA_EXCEEDED` | 租户配额 | 429 |
| `SL-4291` | `RATE_LIMITED` | 频控命中 | 429 |
| `SL-5000` | `INTERNAL_ERROR` | 内部错误（含 CH 不可达） | 500 / 503 |

这些码只出现在 JSON 信封响应里（管理面 / 统计面）。数据面（jump）的 4xx 是 HTML 落地页，不带错误码，见 §3。

---

## 8. 已知边界

- **不提供 301**，也不提供"关掉统计"的开关。
- 统计接口对能访问 8081 的人开放（只读聚合数字），管理面写接口必须 HMAC。
- `wx_urllink` 目前由 `MockUrlLinkProvider` 返回确定性假链接，真实实现需替换 `UrlLinkProvider` bean
  并设置 `xsl.jump.urllink.provider=urllink`。
- 活动维度"转化"档位尚未接入订单侧数据，恒为 `available=false`。
