# 复盘报告

状态：**本地切片 + 真实 MySQL 行锁抢占已完成复盘**。MQ 触发与多实例分布式部署未验证，不作为整项目最终验收。

## 交付

- [代码入口](../code/README.md)：`task` 包（`TaskModels`、`TaskSchedulerApi`、`TaskScheduler`、`MysqlTaskScheduler`、`TaskWorker`、`TaskHttpServer`、`TaskSchedulerTest`、`MysqlTaskSchedulerTest`）+ 保留的 `TaskLeaseDemo.java`。
- **已实现（WAL 零依赖切片）**：任务注册（幂等/冲突）、租约 + fencing token、重试退避与 DEAD、取消、超时抢占、过期租约恢复、WAL 重放、HTTP 管理端点（`POST /tasks`、`GET /tasks/{id}`、`POST /tasks/{id}/cancel`、`GET /tasks`）。
- **已实现并验证（真实 MySQL 8.0，本机）**：`MysqlTaskScheduler` + `task_schema.sql`——`FOR UPDATE SKIP LOCKED` 抢占、fencing 条件更新、1213/1205 重试；20 个独立连接并发 claim 20 个任务各拿 1 个不重复；旧 token/过期租约被拒；重试退避 + DEAD；取消；过期租约恢复；重开连接后状态仍在（证据：`MysqlTaskSchedulerTest`，默认库 `task_kb`）。
- **未实现（planned）**：MQ 触发执行、多实例分布式部署（多 JVM 共享 MySQL 调度）、完整容量压测（已有的是并发正确性专项测试，不是 QPS/P99 压测）。

## 失败/根因（本地开发期）

- `Task.leaseToken` 是字段而非 record 访问器，测试中误用 `leaseToken()` 导致编译失败 → 改为字段访问；`TaskView` 是 record 必须用访问器。
- 租约测试写 `complete(..., 600)` 时恰落在租约截止（`500 + 100`），被正确拒绝 → 调整到租约窗口内，属于测试时间点误判而非实现缺陷。
- HTTP 端到端里 `scheduler.claim` 抢到了其它 PENDING 任务 → 租约用例改用独立调度器实例，避免依赖任务表顺序。
- **Worker 提交时间用领取时刻（P03-002）**：执行耗时超过租约时旧时间会误判租约仍有效 → 引入可注入 `TimeSource`，`pollOnce()` 提交时重新取时间；`pollOnce(long nowMs)` 是**确定性测试入口**（领取/提交用同一逻辑时间），不能当生产执行入口，文档已区分。
- **`SKIP LOCKED` + filesort（MySQL 抢占）**：抢占 SQL 若用 `OR` 条件 + `ORDER BY next_run_at_ms, task_id`（含非索引列）会 filesort 并锁住所有匹配行，并发 `SKIP LOCKED` 全被跳过（实测 20 并发只成功 4 个）→ 改为按状态拆 3 个索引范围查询、`ORDER BY` 只用索引列后 20/20。
- **退避参数校验（P03-003）**：`retryBackoffMs < 0` 未拒绝 → 加非负校验（0 = 立即重试）。

## 未解决风险与后续

- `TaskScheduler`（WAL）是单进程内部锁串行，**不等于跨进程调度正确性**；跨进程以 `MysqlTaskScheduler` 为准。
- MQ 触发、多实例分布式部署（多 JVM 共享 MySQL 调度）仍 planned。
- 未做容量压测，不填 QPS/P99 数字。
