# 数据库设计任务

状态：当前为本地事务存储替身（`SeckillStore` 内存 + Append-Only WAL）与内存 Redis 替身（另有真实 Redis 3.0.504 冒烟）；真实 MySQL InnoDB 与 MQ 表结构校验仍为 planned。

交付要求：实体与字段、主外键/唯一约束、查询对应索引、状态/幂等记录、事件 Outbox、任务租约、审计/对账记录。

用真实数据库验证唯一约束竞争、事务回滚、锁等待，不以 H2 替代 MySQL 并发语义。
