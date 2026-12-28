# 基础切片：领域模型与库存预扣

已交付（零依赖，JDK 21）：`seckill.SeckillModels`、`seckill.SeckillStore`、`seckill.InMemoryStockStore`。

## 交付内容

- **模型**：`Reservation`（`INIT/RESERVED/CONFIRMED/SOLD_OUT/ROLLED_BACK/EXPIRED/RECONCILING`）、`Activity`（`available/locked/sold` + `frozen/rebuilding/active/epoch`）、`Order`（`WAIT_PAY/PAID/CANCELLED` + `releaseState`）、`Flow`、`OutboxEvent`、`ReconcileEntry`。
- **指纹**：`activityId + userId + quantity` 的 SHA-256；同键异参 `REQUEST_CONFLICT` 409。
- **库存端口**：`StockStore`（reserve/release/available/epoch/hasReceipt）；内存版 `InMemoryStockStore` 与 Lua 语义逐条对应。
- **持久化端口**：`SeckillStorePort`（WAL 替身 `SeckillStore` + `MysqlSeckillStore`）。
- **WAL 替身**：`SeckillStore` 追加日志重放，模拟表结构与唯一键。

## Gate（已通过）

- 库存守恒、指纹区分数量/活动、初始状态与重建标记（`SeckillModels` 自检）。
- 切片测试 `SeckillSliceTest`：正常预扣、重复请求、状态迁移、冲突 409。
- 证据：`examples.json` 中 `seckill.SeckillModels`、`seckill.SeckillStore`、`seckill.SeckillSliceTest`。
