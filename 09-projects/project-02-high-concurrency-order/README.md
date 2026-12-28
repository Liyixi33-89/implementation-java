# 高并发订单系统

目标：阶段二局部练习，阶段三至四综合。

状态定义（全仓库统一，避免一句「已完成」覆盖不同层次）：
`implemented` 代码已实现 · `tested` 自动化/手动测试已执行通过 · `verified` 有可复查的真实环境验证证据 · `planned` 尚未实现。

| 能力 | 状态 | 证据 |
| --- | --- | --- |
| 领域规则（意图优先、幂等、库存守恒、对账、重建） | implemented + tested | `SeckillSliceTest`、`SeckillRebuildTest` |
| 本地 WAL 存储替身 | implemented + tested | `SeckillStore`、`SeckillSliceTest` |
| 真实 MySQL 8.0 持久化 | implemented + tested + **verified** | `MysqlSeckillStore` + `SeckillMysqlTest`（本机 8.0.45，20 线程抢 5 件恰好 5 成功） |
| 真实 Redis Lua 适配器 | implemented + tested + **verified** | `RespStockStore`（本机 Redis 3.0.504 冒烟通过） |
| RocketMQ Outbox 投递/消费 | implemented + tested + **verified** | `SeckillMqDemo`（本机 RocketMQ 5.3.1，`SEND_OK` + 幂等确认） |
| 跨进程 3 JVM 多实例并发 | implemented + tested + **verified** | `SeckillMultiProcessNode`（共享 MySQL+Redis，30 用户抢 15 件恰好 15 成功） |
| Redis Cluster/Sentinel 路由与故障切换 | implemented + tested + **verified** | `RedisTopologyDemo`、`RedisFailoverDemo`、`RedisTopologyDemo` |
| MySQL 主从复制 | implemented + tested + **verified** | `MysqlReplicationDemo`（IO/SQL 双 Yes、lag 0） |
| HTTP 端点 / `/health` / 限流 | implemented + tested | `SeckillHttpServer`、`SeckillBenchmarkRunner` |
| 服务注册中心 / 健康摘除 / peer 高可用 / 持久化 | implemented + tested | `ServiceRegistry`、`ServiceDiscoveryDemo`、`RegistryHaDemo` |
| 网关（路由/重试/限流/多实例/订阅缓存） | implemented + tested | `SeckillGateway`、`GatewayDemo`、`GatewayHaDemo` |
| 取消后 Redis 释放恢复（releaseState + recover + reconcile） | implemented（代码）+ implemented（测试代码）；**完整验收 pending** | `CancelOutboxConsistencyDemo`；`MysqlCancelReleaseRecoveryTest`（真实 MySQL+Redis，CI 无中间件时 SKIP，本地执行通过但证据未纳入 CI → **不标 verified**） |
| 网关限流任意业务 key 配置化 | planned | — |
| 真实认证层（OAuth/登录） | planned | — |

业务范围：可靠预扣事实、请求幂等、锁定/确认/释放、重复/乱序消息、补偿、对账与重建。

架构方向：先单体建模再三业务服务；MQ 至少一次，Redis 非权威资金/库存账本，不假装跨系统原子。

## 当前代码

[代码入口](code/README.md)：`ReservationDemo.java`；统一脚本编译运行其断言。

## 项目文档

- [01-requirements/product-requirements.md](01-requirements/product-requirements.md)
- [01-requirements/business-rules.md](01-requirements/business-rules.md)
- [02-architecture/architecture.md](02-architecture/architecture.md)
- [02-architecture/database-design.md](02-architecture/database-design.md)
- [02-architecture/api-design.md](02-architecture/api-design.md)
- [03-implementation/phase-01-basic.md](03-implementation/phase-01-basic.md)
- [03-implementation/phase-02-order.md](03-implementation/phase-02-order.md)
- [03-implementation/phase-03-inventory.md](03-implementation/phase-03-inventory.md)
- [03-implementation/phase-04-mq.md](03-implementation/phase-04-mq.md)
- [03-implementation/phase-05-optimization.md](03-implementation/phase-05-optimization.md)
- [04-testing/test-cases.md](04-testing/test-cases.md)
- [04-testing/concurrency-test.md](04-testing/concurrency-test.md)
- [04-testing/failure-test.md](04-testing/failure-test.md)
- [05-review/technical-decisions.md](05-review/technical-decisions.md)
- [05-review/problems-and-solutions.md](05-review/problems-and-solutions.md)
- [05-review/interview-summary.md](05-review/interview-summary.md)
- [06-reports/benchmark-report.md](06-reports/benchmark-report.md)
- [06-reports/retrospective.md](06-reports/retrospective.md)

## Gate

规则 Demo 通过 → 独立编码与边界测试 → 真实持久层/协议 → 并发/故障 → 实际报告。每步需证据；最小代码通过不自动标 completed。
