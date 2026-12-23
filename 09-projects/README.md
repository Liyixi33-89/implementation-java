# 实战项目入口

先基础后分布式，不在起步阶段堆四套大型系统。项目名按本页统一，避免早期建议中项目编号重复。

| 项目 | 定位 | 当前代码/范围 |
| --- | --- | --- |
| [01 用户与订单管理](project-01-order-system/README.md) | 基础业务切片 → 模块化电商后台 | JDK 21 分层工程 + WAL 持久化 + HttpServer E2E + 本地压测报告（MySQL/Spring 集成 planned） |
| [02 高并发订单](project-02-high-concurrency-order/README.md) | Redis/MQ/幂等/故障恢复 | 内存请求意图、预扣确认与回滚规则 Demo；持久化恢复和真实中间件 planned |
| [03 任务调度平台](project-03-task-platform/README.md) | 执行、租约、重试与 fencing | 任务租约 token Demo；分布式部署 planned |
| [配置治理拓展](extension-config-platform/README.md) | P2 选做 | 版本发布冲突 Demo；非主线验收 |

项目 01 已有可运行的本地 HTTP 和 WAL 重放，真实 MySQL、Redis 或 MQ 集成仍未交付；其余项目仍是规则 Demo，不能作为重启恢复、跨进程正确性或真实部署证据。需求、架构、实施、测试、复盘、报告按目录维护；未实测报告不填数字。

## 历史设计

保留 `docs/02` 和 `docs/03` 原稿，[边界登记](legacy-review.md) 指出必须先修的风险。正常/并发/宕机/补偿时序需先评审再编码，单进程 Demo 不证明分布式正确性。

主线时间以 [四阶段能力路线](../00-overview/learning-roadmap.md) 为准。两个完整项目不要求同周完成，任务平台和配置治理在主订单 Gate 后再实施。
