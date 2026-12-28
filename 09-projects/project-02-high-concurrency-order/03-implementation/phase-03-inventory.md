# 资源与数据切片：真实 MySQL 持久化与 Redis 适配器

已交付：`seckill.MysqlSeckillStore` + `seckill_schema.sql`、`seckill.RespStockStore`（真实 Redis RESP+Lua）、`ClusterStockStore`、`SentinelStockStore`。

## 交付内容

- **MySQL 8.0 物理模型**（`seckill_schema.sql`）：`sk_activity` / `sk_reservation` / `sk_orders` / `sk_flow` / `sk_outbox` / `sk_reconcile` / `sk_audit` / `sk_seq`。
- **并发安全**：条件更新（库存 `available>=?`、订单 `status='WAIT_PAY' AND version=?`）、`INSERT IGNORE` 唯一键占位防重复锁定、`FOR UPDATE SKIP LOCKED` 领取 Outbox、1213/1205 重试；`sk_orders.release_state` 记录跨系统释放状态。
- **Redis 适配器**：`RespStockStore` 走真实 RESP 协议 + Lua（预扣/归还/epoch/receipt 幂等）；`ClusterStockStore` 走 Cluster 路由（同槽 + `MOVED`/`ASK`）；`SentinelStockStore` 主节点发现与重连。
- **连接参数**：`KB_DB_URL`/`KB_DB_USER`/`KB_DB_PASSWORD` 或 `-Dkb.db.*`，默认库 `sk`（与项目一 `order_kb` 隔离），不硬编码口令。

## Gate（已通过）

- `MysqlSeckillStore` 自测（真实 MySQL）：init/lock 幂等/pay。
- `SeckillMysqlTest`：真实 MySQL 持久化、20 线程抢 5 件恰好 5 成功 15 售罄、重启一致、对账 0 差异、Outbox 写入/领取/确认。
- Redis：`RespStockStore` 真实 Redis 冒烟；Cluster/Sentinel 拓扑验证（`RedisTopologyDemo`/`RedisFailoverDemo`）。
