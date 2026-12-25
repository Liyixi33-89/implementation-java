# 数据库设计任务

状态：**已实现真实 MySQL 8.0 持久化**（`MysqlSeckillStore` + `seckill_schema.sql`：7 张 InnoDB 表，条件更新 + 事务 + `FOR UPDATE SKIP LOCKED` Outbox 领取 + 1213/1205 重试，20 线程抢 5 件实测通过）；同时保留 `SeckillStore`（内存 + Append-Only WAL）作为离线替身；Redis 有内存替身 + 真实 Redis 3.0.504 适配器（`RespStockStore`）。Redis/MySQL 集群拓扑压测仍为 planned。

交付要求：实体与字段、主外键/唯一约束、查询对应索引、状态/幂等记录、事件 Outbox、任务租约、审计/对账记录。

用真实数据库验证唯一约束竞争、事务回滚、锁等待，不以 H2 替代 MySQL 并发语义。
