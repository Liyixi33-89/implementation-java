# 技术决策记录

## ADR-001：首版采用 JDK 21 零第三方依赖分层工程（2026-12-22）
- **选择**：基于 JDK 21 `HttpServer`、`HttpClient` 与本地 WAL 适配器先落地可运行工程。
- **证据**：98 个示例/模块通过，HTTP 端到端并发与故障注入通过。
- **代价**：用单机锁 + WAL 模拟本地事务与持久化，不能直接证明 MySQL InnoDB 间隙锁与跨进程幂等。

## ADR-002：幂等状态机 + WAL 重放恢复替代“60s 自动重入”（2026-12-23）
- **问题**：若独立 claim 事务后在业务提交与状态回写之间崩溃，简单按租约超时重新执行会导致重复下单。
- **决定**：`claimIdempotency` 租约过期只返回 `NEEDS_RECOVERY`，由 `recoverIdempotency` 按 `(userId, requestId)` 先反查业务订单表决定 `BACKFILLED` 或 `REEXECUTABLE`，同时业务表保留 `(userId, requestId)` 唯一键兜底。
- **证据**：`WalOrderStore.main` 与 `OrderApplication.main` 注入崩溃重放与越权恢复验证通过。
- **代价**：增加一次恢复核查状态流转，对账逻辑需覆盖幂等记录与订单一致性。

## ADR-003：Reservation 归属记录与强审计同事务写入（2026-12-23）
- **问题**：仅靠商品汇总 `locked` 无法证明某订单是否仍占用库存；审计异步写容易在业务回滚时产生假审计。
- **决定**：`commitOrder`、`payOrder`、`cancelOrder` 在同一事务中同步更新 `orders`、`reservationsByOrder`、`ledgers`、`outbox`、`audits` 与 `skus`。
- **撤销/演进条件**：后续引入 Spring Boot + MySQL 8.0 时，保持 `OrderStorePort` 端口不变，新增 `JdbcOrderStore` 适配器替换 `WalOrderStore`。
