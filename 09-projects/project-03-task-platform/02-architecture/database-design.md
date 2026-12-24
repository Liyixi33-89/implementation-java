# 数据库设计任务

状态：当前为本地事务替身（`TaskScheduler` 单进程锁 + Append-Only WAL）；真实 MySQL 行锁抢占（`FOR UPDATE SKIP LOCKED`）与表结构校验仍为 planned。

交付要求：实体与字段、主外键/唯一约束、查询对应索引、状态/幂等记录、事件 Outbox、任务租约、审计/对账记录。

用真实数据库验证唯一约束竞争、事务回滚、锁等待，不以 H2 替代 MySQL 并发语义。
