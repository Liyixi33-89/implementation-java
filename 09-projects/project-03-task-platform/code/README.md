# 代码入口

[TaskLeaseDemo.java](TaskLeaseDemo.java) 是零依赖规则 Demo，含显式断言；不等于完整系统。

`java 09-projects/project-03-task-platform/code/TaskLeaseDemo.java`

## 任务调度工程切片（JDK 21，零第三方依赖）

| 模块 | 文件 | 职责 |
| --- | --- | --- |
| 模型 | [TaskModels.java](task/TaskModels.java) | `TaskSpec` 校验、`Task` 状态（PENDING/RUNNING/SUCCEEDED/FAILED/DEAD/CANCELLED）、`TaskView`、`ExecutionResult`（成功/可重试/不可重试）、`TaskHandler`/`TaskRegistry` |
| 调度器 | [TaskScheduler.java](task/TaskScheduler.java) | 注册（同 taskId 同 spec 幂等、异 spec 冲突）、`claim`（PENDING/退避到期/租约过期可抢占，token 递增）、`complete`/`fail`（token + 租约校验）、重试退避与 DEAD、取消、`recoverExpired`、Append-Only WAL 重放 |
| 执行者 | [TaskWorker.java](task/TaskWorker.java) | `pollOnce`/`drain`：抢占 → 调 handler → 提交结果（异常转可重试） |
| HTTP 端点 | [TaskHttpServer.java](task/TaskHttpServer.java) | JDK `HttpServer` + 有界线程池：`POST /tasks`、`GET /tasks/{id}`、`POST /tasks/{id}/cancel`、`GET /tasks`；内建端到端用例 |
| 专项验收 | [TaskSchedulerTest.java](task/TaskSchedulerTest.java) | lease/fencing、重试退避与 DEAD、取消语义、超时抢占、20 线程抢占互斥、过期租约恢复、WAL 重放 |
| 端口 | [TaskSchedulerApi.java](task/TaskSchedulerApi.java) | 调度器端口（WAL 与 MySQL 实现共享同一语义） |
| 真实 MySQL 调度器 | [MysqlTaskScheduler.java](task/MysqlTaskScheduler.java) + [task_schema.sql](task/task_schema.sql) | InnoDB：`FOR UPDATE SKIP LOCKED` 抢占、fencing 条件更新、1213/1205 重试；`task_kb` 库 |
| MySQL 验收 | [MysqlTaskSchedulerTest.java](task/MysqlTaskSchedulerTest.java) | 20 独立连接各抢 1 个任务不重复、旧 token/过期租约被拒、重试+DEAD、取消、过期恢复、重启持久化 |

## 当前边界

WAL 替身 `TaskScheduler` 为单进程内部锁串行（零依赖默认实现）；真实 MySQL 8.0 行锁抢占已验证（`MysqlTaskSchedulerTest`）。
**未接入**：MQ 触发执行、多实例分布式部署（多 JVM 共享 MySQL 调度）。
