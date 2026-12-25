# 测试用例任务

当前已交付并通过的本地零依赖测试用例（由 `python -B scripts/run_examples.py` 统一编译执行）：

| 类别 | 覆盖场景 | 所在测试入口 |
| --- | --- | --- |
| 领域不变量 | `available + locked + sold == total` 守恒、超库存拒单（422）、指纹稳定与区分参数 | [OrderDomain.java](../code/order/domain/OrderDomain.java) |
| 参数校验 | 缺 `Idempotency-Key` / 缺 `sku` / 数量越界一次性返回字段级 `FieldError` 列表（400） | [OrderApplication.java](../code/order/application/OrderApplication.java) / [OrderHttpServer.java](../code/order/interfaces/OrderHttpServer.java) |
| 认证与越权 | 缺 `X-User-Id` 返回 401；非订单归属用户查/付/取消返回 403；不存在返回 404 | [OrderHttpServer.java](../code/order/interfaces/OrderHttpServer.java) |
| 幂等与冲突 | 首次 201；同键同参 200 回放原订单；同键不同参返回 409 `IDEMPOTENCY_CONFLICT` | [OrderApplication.java](../code/order/application/OrderApplication.java) / [OrderHttpServer.java](../code/order/interfaces/OrderHttpServer.java) |
| 状态迁移 | `WAIT_PAY -> PAID` 后拒绝取消（409）；`WAIT_PAY -> CANCELLED` 后释放预扣库存并拒绝再次取消 | [OrderLifecycleDemo.java](../code/OrderLifecycleDemo.java) / [WalOrderStore.java](../code/order/infrastructure/WalOrderStore.java) |
| 对账核查 | 订单 ↔ Reservation 归属 ↔ 库存流水 ↔ Outbox 逐笔核对 0 差异 | [WalOrderStore.java](../code/order/infrastructure/WalOrderStore.java) |

**已覆盖（真实 MySQL 8.0.45，`MysqlOrderStore` 自测）**：单事务提交订单/库存/Reservation/流水/Outbox/审计、崩溃后回填幂等、同键异参 409 语义、支付后不可取消（条件更新）、Outbox 领取/确认/消费幂等、**10 并发抢 8 件恰好 8 成功 2 失败**、对账 0 差异、库存守恒。

**已覆盖（真实 MySQL 并发专项，`MysqlOrderStoreConcurrencyTest`）**：4 连接 `FOR UPDATE SKIP LOCKED` 并发领取 30 条无重复、30 连接抢 10 件恰好 10 成功 20 库存不足、行锁等待触发 **1205**（约 1s）、并发支付/取消 1 赢家 1 STATE_CONFLICT、取消后库存守恒与对账 0 差异、死锁(1213)/锁等待(1205) 重试 3 次退避。

**已覆盖（跨进程，`MultiProcessNode`）**：3 个独立 JVM 共享同一 MySQL，跨进程并发同一幂等键只有 1 个创建、收敛后全部节点重放同一订单号、共享库库存守恒。

**尚未覆盖**：Redis 集成（项目一）、MySQL 集群（主从/Cluster）压测、多实例服务发现与健康检查。
