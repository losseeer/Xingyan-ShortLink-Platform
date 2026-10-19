# ADR-001：把 gateway / admin / consumer 合并为一个部署单元，jump 保持独立

- 状态：proposed
- 日期：2026-10-19
- 相关：SEL-002、REQ-003、REQ-010

## 背景

现有仓库是 6 个 Maven 模块、单机 compose 起 10 个容器：nginx、gateway、admin、jump×2、consumer、mock、MySQL、Redis、Kafka、ClickHouse。定位卡把维护预算钉在 **10-15 小时/周**，并明确"不新增分布式组件"。

同时有一条已经用演练证明的性质：**管理面宕机不影响存量链接跳转**（`accept-m1-10.sh` 的控制面宕机段、8.3 的 M 段）。这条性质来自部署边界，不是来自代码分层。

## 决策

- `sl-gateway`、`sl-admin`、`sl-consumer` 合并为一个 Spring Boot 进程（`sl-app`），模块仍保留为 Maven module，靠包边界与 enforcer 规则约束依赖方向。
- `sl-jump` 保持独立进程，保留两实例。原因不是吞吐，而是故障隔离：数据面不能因为管理面 OOM、GC 或部署重启而中断。
- `sl-mock` 只在 demo profile 启动，不进入生产 compose。

## 代价

- **故障域合并**：consumer 的内存或线程问题会连带 admin。缓解是给 `sl-app` 设内存上限、把消费批大小压到可回退的范围，并在 8.3 演练里新增"consumer 异常不影响创建链接"一行。
- **部署粒度变粗**：改一行管理面代码要重启整个 app。以每天最多一次发布的频率，这个代价可接受。
- **包边界会腐化**：合并后"跨模块直接 import"变得容易。必须靠 maven-enforcer 的 bannedDependencies 与一条 ArchUnit 规则守住，否则半年后就是一个真正的单体泥球。

## 复审条件

- 任一面需要独立扩缩容（例如 consumer 追不上而 admin 空闲）；
- `sl-app` 单进程内存超过主机一半，或一次重启影响两个以上面的可用性；
- 出现第二个开发者，模块边界的人工维护成本下降，可以重新拆开。

## 被否决的方案

| 方案 | 否决理由 |
|---|---|
| 维持 6 进程 | 10 个容器的启停、日志、升级全要人工，直接吃掉维护预算 |
| 全部合成一个进程（含 jump） | 丢掉"管理面宕机不影响跳转"这条已验证的性质，8.3 的 M 段会失效 |
