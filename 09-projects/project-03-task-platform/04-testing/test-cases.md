# 测试用例任务

当前已交付并通过的本地零依赖测试（由 `python -B scripts/run_examples.py` 统一编译执行）：

| 类别 | 覆盖场景 | 所在测试入口 |
| --- | --- | --- |
| 参数校验 | 空 `taskId`、缺 `handler`、负 `maxRetries`、非正 `timeoutMs` 拒绝（400） | [TaskModels.java](../code/task/TaskModels.java) / [TaskHttpServer.java](../code/task/TaskHttpServer.java) |
| 注册幂等与冲突 | 同 `taskId` 同 spec 重复注册幂等 201；同 `taskId` 异 spec 返回 409 `TASK_CONFLICT` | [TaskHttpServer.java](../code/task/TaskHttpServer.java) |
| 执行与状态迁移 | `pollOnce` 抢占→执行→提交；`PENDING → RUNNING → SUCCEEDED`；未知 handler 转不可重试失败；重复提交被拒 | [TaskWorker.java](../code/task/TaskWorker.java) / [TaskSchedulerTest.java](../code/task/TaskSchedulerTest.java) |
| 重试与终态 | 可重试失败 → `FAILED` + 退避到期后可再抢占；超过 `maxRetries` → `DEAD` 不可再抢占 | [TaskSchedulerTest.java](../code/task/TaskSchedulerTest.java) |
| 取消 | `RUNNING` 取消后旧 token 提交被拒；已取消/成功/DEAD 不可再取消（409）；取消后不可再抢占 | [TaskSchedulerTest.java](../code/task/TaskSchedulerTest.java) |
| 租约与 fencing | 租约过期可被新 worker 抢占且 token 递增；旧 token / 过期 token 提交均被拒 | [TaskSchedulerTest.java](../code/task/TaskSchedulerTest.java) / [TaskHttpServer.java](../code/task/TaskHttpServer.java) |
| 恢复与持久化 | `recoverExpired` 将过期 `RUNNING` 标回 `FAILED`（可重试）或 `DEAD`；WAL 重放后状态/结果一致 | [TaskSchedulerTest.java](../code/task/TaskSchedulerTest.java) |

**尚未覆盖**：真实 MySQL（`SELECT ... FOR UPDATE SKIP LOCKED` 抢占）与多实例分布式调度、MQ 触发执行（planned）。
