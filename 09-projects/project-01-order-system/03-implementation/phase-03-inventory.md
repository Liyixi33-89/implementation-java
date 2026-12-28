# 资源与数据切片：真实 MySQL 8.0 持久化

已交付：`order.infrastructure.MysqlOrderStore` + `schema.sql`（InnoDB 九张表）。

## 交付内容

- **表**：`sku_stock` / `orders` / `reservation` / `idempotency` / `stock_ledger` / `outbox_event` / `audit_log` / `consumed_event` / `id_seq`。
- **事务边界**：下单/支付/取消在**单个 JDBC 事务**内原子提交订单、库存、Reservation、流水、Outbox、审计；任一步失败整体回滚。
- **并发安全**：库存条件更新（`available >= ?`）、订单条件更新（`status='WAIT_PAY' AND version=?`）、幂等键唯一 + 条件更新、`id_seq` 自增取号；`FOR UPDATE SKIP LOCKED` 领取 Outbox；1213/1205 重试。
- **跨进程**：`MultiProcessNode`（3 JVM 共享 MySQL，跨进程同键只 1 创建、收敛后同订单号、库存守恒）。
- **连接参数**：`KB_DB_URL`/`KB_DB_USER`/`KB_DB_PASSWORD` 或 `-Dkb.db.*`，默认库 `order_kb`；MySQL 不可达输出 SKIP + 离线 schema 校验。

## Gate（已通过）

- `MysqlOrderStore`（真实 8.0.45）：10 并发抢 8 件恰好 8 成功 2 失败、对账 0 差异、库存守恒。
- `MysqlOrderStoreConcurrencyTest`：4 连接 `SKIP LOCKED` 领 30 条无重复、30 连接抢 10 件恰好 10 成功、1205 锁等待、1213 死锁重试。
- `MultiProcessNode`：3 JVM 跨进程幂等（verified）。
