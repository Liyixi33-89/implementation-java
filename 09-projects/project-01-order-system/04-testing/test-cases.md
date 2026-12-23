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

**尚未覆盖**：真实 MySQL 8.0 InnoDB 行锁等待与唯一约束竞争集成测试（后续接入 `mysql-connector-j` + Docker MySQL 后补齐）。
