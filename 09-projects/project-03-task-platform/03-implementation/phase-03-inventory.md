# 资源与数据切片：WAL 与真实 MySQL 行锁抢占

已交付：`task.TaskScheduler`（WAL 替身）+ `task.MysqlTaskScheduler` + `task_schema.sql`。

## 交付内容

- **WAL 替身**：`TaskScheduler` 单进程内部锁串行 + Append-Only WAL 重放（零依赖默认测试）。
- **MySQL 8.0 物理模型**（`task_schema.sql`）：`task_spec`（状态/`lease_token`/`owner`/`lease_deadline_ms`/`attempts`/`next_run_at_ms`）、`task_audit`；索引 `idx_task_claimable(status, next_run_at_ms)`、`idx_task_lease(status, lease_deadline_ms)`、`idx_task_owner(owner)`。
- **抢占**：`FOR UPDATE SKIP LOCKED`——按状态拆 3 个索引范围查询（`PENDING`/`FAILED`/过期 `RUNNING`），`ORDER BY` 只用索引列（避免 filesort 锁全表）。
- **fencing**：`complete`/`fail` 条件更新 `WHERE status='RUNNING' AND lease_token=? AND lease_deadline_ms>?`（0 行 → false）；`cancel` 置 `CANCELLED` 且 `lease_token+1`。
- **重试**：1213/1205 有限重试（20/40/80ms 退避）；默认库 `task_kb`（与 `order_kb`/`sk` 隔离），连接参数 `KB_DB_*`。

## Gate（已通过）

- `MysqlTaskSchedulerTest`（真实 MySQL 8.0）：注册幂等/冲突、20 独立连接并发 claim 20 个任务各拿 1 个不重复、旧 token/过期租约被拒、重试退避 + DEAD、取消、过期租约恢复、重开连接后状态仍在。
- 并发坑位：`SKIP LOCKED` + filesort 实测 20 并发只成功 4 个 → 改为索引范围查询后 20/20。
