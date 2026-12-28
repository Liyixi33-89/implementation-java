# 架构

先单进程任务状态机，再 DB 抢占与租约；旧执行者失去 token 后不得提交结果。

## 已实现的架构（代码路径）

| 层 | 实现 | 代码 |
| --- | --- | --- |
| 领域模型 | `TaskSpec` 校验、任务状态（PENDING/RUNNING/SUCCEEDED/FAILED/DEAD/CANCELLED）、`ExecutionResult`（成功/可重试/不可重试） | `code/task/TaskModels.java` |
| 调度器 | 注册（同 spec 幂等/异 spec 冲突）、`claim`（token 递增）、`complete`/`fail`（token+租约校验）、重试退避与 DEAD、取消、`recoverExpired`、Append-Only WAL 重放 | `code/task/TaskScheduler.java` |
| 执行者 | `pollOnce`/`drain`：抢占 → 调 handler → 提交结果（异常转可重试） | `code/task/TaskWorker.java` |
| 接入层 | JDK `HttpServer` + 有界线程池：`POST /tasks`、`GET /tasks/{id}`、`POST /tasks/{id}/cancel`、`GET /tasks` | `code/task/TaskHttpServer.java` |
| 验收 | lease/fencing、重试退避与 DEAD、取消、超时抢占、20 线程抢占互斥、过期租约恢复、WAL 重放 | `code/task/TaskSchedulerTest.java` |
| 真实持久化 | MySQL 8.0 InnoDB：`task_spec` / `task_audit`，`FOR UPDATE SKIP LOCKED` 抢占 + fencing 条件更新、register 唯一键冲突重读幂等、recoverExpired 批量上限 100 | `code/task/MysqlTaskScheduler.java` + `task_schema.sql` |
| 端口打通 | `TaskWorker` / `TaskHttpServer` 依赖 `TaskSchedulerApi`（WAL 或 MySQL 实现均可驱动） | `TaskSchedulerApi.java` |

**Fencing 边界（如实）**：`lease_token` + 租约截止时间只保证「旧 Worker 不能再提交任务状态」（DB 侧条件更新 0 行）；**不保证旧 Worker 不再执行外部副作用**（发消息/调下游/支付）。接入真实 handler 需业务幂等键、下游 fencing 校验或 Outbox，不能宣称外部执行 exactly-once。

## 真实验证过的能力（本地零依赖，`run_examples.py` 门禁）

- 20 线程同时 `claim` 同一任务 → 恰好 1 个赢家、token 只递增 1 次。
- 租约过期可被新 worker 抢占，旧 token 提交被拒；取消后旧执行者提交被拒。
- 10 线程并发注册同名任务只创建 1 个任务。
- 重试超过 `maxRetries` → `DEAD`；`recoverExpired` 将过期 `RUNNING` 标回 `FAILED`/`DEAD`。
- WAL 重放后状态、结果、attempts、token 一致。

## 真实验证（MySQL 8.0）

`MysqlTaskScheduler` + `task_schema.sql`（`task_spec`/`task_audit`）：
- `FOR UPDATE SKIP LOCKED` 抢占：20 个独立连接并发 claim 20 个任务 → 各拿 1 个、无重复（`MysqlTaskSchedulerTest`）。
- fencing token 条件更新：旧 token / 过期租约提交 0 行 → 拒绝。
- 重试退避与 DEAD、取消、过期租约恢复、重开连接后状态仍在。
- ⚠️ 踩坑：抢占 SQL 若用 `OR` 条件 + `ORDER BY next_run_at_ms, task_id`（或 ORDER BY 含非索引列）会触发 filesort，
  `FOR UPDATE` 先锁全部匹配行 → 并发 `SKIP LOCKED` 全被跳过（实测 20 并发只成功 4 个）；
  改为按状态拆 3 个索引范围查询、`ORDER BY` 只用索引列后 20/20。

## 仍未完成

- MQ 触发执行、多实例分布式部署（多 JVM 共享 MySQL 的调度）。
- `TaskScheduler` 单进程内部锁串行 + WAL 是零依赖默认实现，**不等于跨进程调度正确性**（跨进程以 MySQL 实现为准）。

## 状态定义

`implemented` 代码已实现 · `tested` 测试已执行通过 · `verified` 有可复查真实环境验证证据 · `planned` 尚未实现。
当前：领域/调度/执行者/HTTP/WAL = implemented + tested；真实 MySQL 抢占 = verified；MQ/多实例 = planned。

## 实施设计五条时序

正常、重复、超时、宕机、补偿五条时序，标数据所有者与事务边界（见各阶段文档）。
