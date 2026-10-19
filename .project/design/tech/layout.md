# 目录结构与模块边界（目标形态）

## 模块

```
Xingyan-ShortLink-Platform/
├── sl-common/          归因拼接、短码生成、错误码、事件 DTO
├── sl-jump/            数据面：302 / 中间页 / 频控 / WAL
├── sl-app/             管理面合并单元（原 gateway + admin + consumer + push）
│   ├── gateway/        验签、时间戳、nonce、租户注入
│   ├── link/           签发、规则编译、域名选域、outbox 同步
│   ├── stats/          五条只读接口、分钟聚合写入
│   ├── push/           归因回传、订单接收、对账出口
│   └── retention/      保留期清理、按租户删除与导出
├── sl-console-web/     Vue 3 看板 + 登录页（不进 Maven reactor）
├── sl-mock/            演示用购票页与宣发平台（仅 demo profile）
├── deploy/             compose、nginx、初始化 SQL、TLS
├── scripts/            accept-*.sh、drill-*.sh、backup/restore
├── bench/              压测脚本与 reports/ 存档
└── docs/               DESIGN、DEVELOPMENT_PLAN、iterations
```

## 每个模块的职责边界

| 模块 | 只做 | 不做 |
|---|---|---|
| `sl-common` | 纯函数与 DTO：拼参数、生成短码、错误码枚举 | 不碰数据库、不读配置、不发 HTTP |
| `sl-jump` | 读路由、判频控、出 302/200、投递事件 | 不写业务表；不调用 `sl-app`；不解析规则以外的业务语义 |
| `sl-app/gateway` | 验签、时间窗、nonce、注入 tenant | 不访问业务库（只读凭据缓存） |
| `sl-app/link` | 签发与规则、outbox、选域 | 不直接改缓存（走 outbox 同步器） |
| `sl-app/stats` | 读聚合、写分钟桶 | 不在请求线程里扫全表；不做跨租户聚合 |
| `sl-app/push` | 回传、订单、对账 | 不阻塞下一轮；失败只记录不重试到死 |
| `sl-app/retention` | 分区删除、租户删除/导出 | 不做软删除以外的数据改写 |
| `sl-console-web` | 只读展示 + 登录 | 不持有任何写权限凭据；不在前端算指标 |

## 不允许跨越的边界

1. `sl-jump` **不得**依赖 `sl-app`（maven-enforcer + 依赖方向检查）。数据面必须能在管理面停机时独立存活。
2. `sl-common` **不得**依赖 Spring 上下文；它是纯函数层。
3. `sl-app` 内部 `gateway` **不得**直接调用 `link` 的 Mapper；只能经 service 接口，否则合并后会变成泥球。
4. `sl-console-web` **不得**直接请求数据库或内部接口；只经 nginx 反代到 `/api/v1/stats/**`。
5. `sl-mock` **不得**进入生产 compose；它扮演的是外部系统。

## 代码组织上的两个取舍

- **保留 Maven 多模块，合并只发生在部署层**。这样 ADR-001 的"进程合并"是可逆的：真要拆回去，改 compose 与启动类即可，代码不动。
- **服务层仍按端口-适配器分层**（`domain` / `usecase` / `adapter`）。合并进程后最容易发生的是"顺手 import 另一个模块的 adapter"，所以依赖检查要写进 `make verify`。

## 新增目录

```
sl-app/src/main/java/.../retention/     保留期清理与删除/导出
sl-app/src/main/java/.../auth/          一次性链接、会话、路由守卫
deploy/compose/tls/                     受信证书（Let's Encrypt，非自签）
scripts/accept-pilot-*.sh               上线阻断项的验收（鉴权、备份、告警）
```

## 命名约定

- 同一个概念只用一套词：`short_code` / `click_id` / `risk_flags` / `risk_score` / `is_bot`，跨 Java、SQL、前端、接口字段保持一致。
- 错误码 `SL-4xxx` 表示客户端可纠正，`SL-5xxx` 表示服务端/依赖故障；不允许同一含义出现两个码。
- 验收脚本命名 `accept-<milestone>-<task>.sh`，编号与 `DEVELOPMENT_PLAN` 的任务号一致。
