# 数据库设计任务

状态：**真实 MySQL 8.0 行锁抢占已实现并本地验证**（`MysqlTaskScheduler` + `task_schema.sql`：`task_spec` / `task_audit` 两张 InnoDB 表，`FOR UPDATE SKIP LOCKED` 抢占 + fencing token 条件更新）；WAL 替身 `TaskScheduler` 仍作为零依赖默认实现。

- 抢占按状态拆成三个索引范围查询（`PENDING` / `FAILED` / 过期 `RUNNING`），`ORDER BY` 只用索引列——加 `task_id` 会触发 filesort 把所有匹配行锁住，并发 `SKIP LOCKED` 会全部跳过（实测 20 并发只成功 4 个 → 修复后 20/20）。
- 索引：`idx_task_claimable(status, next_run_at_ms)`、`idx_task_lease(status, lease_deadline_ms)`。
- 并发实测（`MysqlTaskSchedulerTest`）：20 个独立连接各抢 1 个任务、无重复；旧 token / 过期租约提交被拒；重试退避 + DEAD；取消；过期租约恢复；重启后状态仍在。

交付要求：实体与字段、主外键/唯一约束、查询对应索引、状态/幂等记录、事件 Outbox、任务租约、审计/对账记录。

用真实数据库验证唯一约束竞争、事务回滚、锁等待，不以 H2 替代 MySQL 并发语义。
