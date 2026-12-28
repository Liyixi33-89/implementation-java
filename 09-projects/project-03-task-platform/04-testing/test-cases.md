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

**已覆盖（真实 MySQL 行锁抢占）**：`MysqlTaskSchedulerTest`（本机 MySQL 8.0，**独立测试库 `task_kb_test`**）：注册幂等/冲突、**并发注册**（8 独立连接同 spec 全幂等 / 异 spec 恰好 1 成功其余冲突）、`FOR UPDATE SKIP LOCKED` 20 独立连接各抢 1 个任务不重复、旧 token/过期租约被拒、重试退避 + DEAD、取消、**并发两恢复者 + 批量上限**（`MAX_RECOVER_BATCH` 分批恢复）、重开连接后状态仍在、**TaskWorker 直接驱动 MySQL 调度器**完成执行（端口打通，不只 WAL）。

**隔离约定**：测试不调用 `resetData()` 清共享库；构造器无副作用；仅当库名含 `test` 时测试可清空专属库，结束后按任务 ID 前缀定向删除（`deleteTasksWithPrefix`）；并发线程异常被收集并在断言失败时输出。

**Fencing 边界（如实）**：`lease_token` + 租约截止时间只保证**旧 Worker 不能再提交任务状态**（DB 侧）；**不能保证旧 Worker 不再执行外部副作用**（发消息/调外部服务/支付）。接入真实 handler 时需业务幂等键、下游 fencing 校验或 Outbox，不能宣称 exactly-once。

**尚未覆盖**：多实例分布式部署（多 JVM 进程共享 MySQL 调度）、MQ 触发执行（planned）。
