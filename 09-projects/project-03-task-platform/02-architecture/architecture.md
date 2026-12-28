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

## 真实验证过的能力（本地零依赖，`run_examples.py` 门禁）

- 20 线程同时 `claim` 同一任务 → 恰好 1 个赢家、token 只递增 1 次。
- 租约过期可被新 worker 抢占，旧 token 提交被拒；取消后旧执行者提交被拒。
- 10 线程并发注册同名任务只创建 1 个任务。
- 重试超过 `maxRetries` → `DEAD`；`recoverExpired` 将过期 `RUNNING` 标回 `FAILED`/`DEAD`。
- WAL 重放后状态、结果、attempts、token 一致。

## 仍未完成

- 真实 MySQL 行锁抢占（`SELECT ... FOR UPDATE SKIP LOCKED`）、MQ 触发执行、多实例分布式部署。
- `TaskScheduler` 目前为单进程内部锁串行 + WAL 持久化替身；**不等于跨进程调度正确性**。

## 状态定义

`implemented` 代码已实现 · `tested` 测试已执行通过 · `verified` 有可复查真实环境验证证据 · `planned` 尚未实现。
当前：领域/调度/执行者/HTTP/WAL = implemented + tested；真实 MySQL/MQ/多实例 = planned。

## 实施设计五条时序

正常、重复、超时、宕机、补偿五条时序，标数据所有者与事务边界（见各阶段文档）。
