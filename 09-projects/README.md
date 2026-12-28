# 实战项目入口

先基础后分布式，不在起步阶段堆四套大型系统。项目名按本页统一，避免早期建议中项目编号重复。

状态定义（全仓库统一）：`implemented` 代码已实现 · `tested` 自动化/手动测试已执行通过 · `verified` 有可复查的真实环境验证证据 · `planned` 尚未实现。

| 项目 | 定位 | 当前代码/范围 |
| --- | --- | --- |
| [01 用户与订单管理](project-01-order-system/README.md) | 基础业务切片 → 模块化电商后台 | JDK 21 分层工程 + WAL 持久化 + HttpServer E2E + 本地压测报告 + **真实 MySQL 8.0 InnoDB 适配器**（单事务/条件更新/`SKIP LOCKED` 领取/死锁重试/锁等待/多连接与跨进程并发实测）；Spring 集成 planned |
| [02 高并发订单](project-02-high-concurrency-order/README.md) | Redis/MQ/幂等/故障恢复 | 双日志恢复切片 + 秒杀预扣切片（意图优先、Redis Lua、重建、HTTP 端点、对照压测）+ **真实 RocketMQ 5.3.1 Outbox 投递/消费** + **真实 Redis Lua 栈压测** + **真实 MySQL 8.0 持久化**（`MysqlSeckillStore`，20 线程抢 5 件实测）+ **跨进程 3 JVM 多实例并发**（共享 MySQL+Redis）+ **Redis Cluster/Sentinel 路由与 MySQL 主从复制验证** + **Sentinel 故障切换演练与 `/health` 健康检查** + **服务注册中心与健康驱动摘除/恢复** + **单机 vs Cluster 吞吐对照** + **注册中心高可用（peer 同步）与网关集成（路由/重试/限流）** + **网关多实例高可用与注册中心快照持久化** + **网关跨实例共享限流（Redis 令牌桶）与注册中心 MySQL 持久化** + **网关按用户限流与注册中心 SSE 变更推送** + **网关订阅缓存/断线重连/按 IP 限流** + **按接口维度限流（路径归一化）** + **按活动 id 限流与缓存严格一致性校验** |
| [03 任务调度平台](project-03-task-platform/README.md) | 执行、租约、重试与 fencing | JDK 21 分层切片（租约/fencing + 重试退避 + HTTP 管理端点）+ **真实 MySQL 8.0 行锁抢占**（`MysqlTaskScheduler`：`FOR UPDATE SKIP LOCKED` 20 独立连接各抢 1 个任务）；MQ 集成与多实例部署 planned |
| [配置治理拓展](extension-config-platform/README.md) | P2 选做 | JDK 21 切片（乐观锁版本化 + 回滚 + 审计 + 客户端缓存 + HTTP 端点）；非主线验收 |

项目 01/02/03 与配置治理均已交付可运行的分层切片；项目一已接入本机 MySQL 8.0 InnoDB（真实事务、`FOR UPDATE SKIP LOCKED` 领取、死锁重试、跨进程 3 JVM 共享 MySQL 幂等验证），项目二已接入本机 RocketMQ 5.3.1（真实 Outbox 投递与消费）与真实 Redis Lua 压测，其余真实中间件与集群级压测仍未交付；本地切片不替代生产环境验证。需求、架构、实施、测试、复盘、报告按目录维护；未实测报告不填数字。

## 历史设计

保留 `docs/02` 和 `docs/03` 原稿，[边界登记](legacy-review.md) 指出必须先修的风险。正常/并发/宕机/补偿时序需先评审再编码，单进程 Demo 不证明分布式正确性。

主线时间以 [四阶段能力路线](../00-overview/learning-roadmap.md) 为准。两个完整项目不要求同周完成，任务平台和配置治理在主订单 Gate 后再实施。
