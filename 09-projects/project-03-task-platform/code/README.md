# 代码入口

[TaskLeaseDemo.java](TaskLeaseDemo.java) 是零依赖规则 Demo，含显式断言；不等于完整系统。

`java 09-projects/project-03-task-platform/code/TaskLeaseDemo.java`

## 任务调度工程切片（JDK 21，零第三方依赖）

| 模块 | 文件 | 职责 |
| --- | --- | --- |
| 模型 | [TaskModels.java](task/TaskModels.java) | `TaskSpec` 校验、`Task` 状态（PENDING/RUNNING/SUCCEEDED/FAILED/DEAD/CANCELLED）、`TaskView`、`ExecutionResult`（成功/可重试/不可重试）、`TaskHandler`/`TaskRegistry` |
| 调度器 | [TaskScheduler.java](task/TaskScheduler.java) | 注册（同 taskId 同 spec 幂等、异 spec 冲突）、`claim`（PENDING/退避到期/租约过期可抢占，token 递增）、`complete`/`fail`（token + 租约校验）、重试退避与 DEAD、取消、`recoverExpired`、Append-Only WAL 重放 |
| 执行者 | [TaskWorker.java](task/TaskWorker.java) | 依赖 `TaskSchedulerApi` 端口（WAL 或 MySQL 实现都可驱动）：`pollOnce`/`drain`：抢占 → 调 handler → 提交时重新取时间校验租约 |
| HTTP 端点 | [TaskHttpServer.java](task/TaskHttpServer.java) | 依赖 `TaskSchedulerApi` 端口；JDK `HttpServer` + 有界线程池：`POST /tasks`、`GET /tasks/{id}`、`POST /tasks/{id}/cancel`、`GET /tasks`；内建端到端用例 |
| 专项验收 | [TaskSchedulerTest.java](task/TaskSchedulerTest.java) | lease/fencing、重试退避与 DEAD、取消语义、超时抢占、20 线程抢占互斥、过期租约恢复、WAL 重放 |
| 端口 | [TaskSchedulerApi.java](task/TaskSchedulerApi.java) | 调度器端口（WAL 与 MySQL 实现共享同一语义） |
| 真实 MySQL 调度器 | [MysqlTaskScheduler.java](task/MysqlTaskScheduler.java) + [migrations/](task/migrations/README.md) | InnoDB：`FOR UPDATE SKIP LOCKED` 抢占、fencing 条件更新、统一事务边界（commit 只在 tx 模板；1213/1205 重试，commit 失败不重放）、register 唯一键冲突重读幂等、recoverExpired(now, batchSize) 批量上限 100、token/时间 `addExact` 防溢出；Schema 初始化只走 `migrations/V*.sql`（`GET_LOCK` 串行化多实例迁移 + 表/列/索引完整校验）；默认库 `task_kb`；构造器不清库，清理仅 `resetDataIfTestDb()`（仅 `*_test` 库） |
| 测试清理脚本 | [task_test_cleanup.sql](task/task_test_cleanup.sql) | 仅测试专用库显式执行；`task_schema.sql` 已降级为纯模型文档（不含建表语句）；初始化唯一真源见 [migrations/README.md](task/migrations/README.md) |
| MySQL 验收 | [MysqlTaskSchedulerTest.java](task/MysqlTaskSchedulerTest.java) | 独立测试库 `task_kb_test`：旧库无版本记录的安全升级（补列/补索引/保留历史数据）、残缺库拒绝启动、严格结构校验（默认值/AUTO_INCREMENT/索引唯一性与列序）、10 实例并发初始化、构造器不清数据、20 连接并发注册、20 连接并发 claim + DB 侧 owner/token 校验、旧 token 被拒、重试+DEAD、取消、并发+批量恢复、claim/recover 交叉竞争、重启持久化、**TaskWorker 与 HTTP 端点共用同一 MySQL 数据源** |

## 当前边界

WAL 替身 `TaskScheduler` 为单进程内部锁串行（零依赖默认实现）；真实 MySQL 8.0 行锁抢占已验证（`MysqlTaskSchedulerTest`，独立测试库 + 按前缀定向清理，不清共享库）。
**Fencing 边界**：`lease_token` 只阻止旧 Worker **提交任务状态**，不阻止它**执行外部副作用**（发消息/调下游/支付）；接入真实 handler 需业务幂等键、下游 fencing 校验或 Outbox。
**未接入**：MQ 触发执行、多实例分布式部署（多 JVM 共享 MySQL 调度）。

## MySQL 清理与调度策略（显式约定）

- **清理入口**：构造器只建库/建表/补列，绝不删数据；`resetDataIfTestDb()` 要求当前库名匹配 `*_test`（例如 `task_kb_test`），生产库 `task_kb` 调用会直接抛 `IllegalStateException`。**测试进程不做跨进程全表清理**：每个进程只按自身 uuid 前缀创建/清理任务，多进程共享 `task_kb_test` 时互不干扰。测试脚本 [task_test_cleanup.sql](task/task_test_cleanup.sql) 仅由该显式入口读取，不要手工对共享库执行。
- **Schema 初始化**：唯一真源是 `migrations/V*.sql`。空库从 V001 逐版本执行；两张表已存在但无迁移记录的旧库走受控升级（识别核心列 → 补缺失列/索引 → 完整校验通过后才写 `LEGACY_BASELINE` 基线记录，不伪标 V001/V002，保留历史数据）；已有记录的库补跑未应用版本；只存在部分业务表或旧库缺核心列则拒绝启动要求人工确认。
- **并发互斥**：多实例同时启动由 MySQL `GET_LOCK` 串行化；锁名 = `task_schema_` + 库名 SHA-256 前 16 字节（固定 44 字符 < 64 上限），迁移与 `repairSchemaIfMissing()` 共用同一把锁；释放锁不再附加 `commit()`，失败时以 suppressed 保留原始异常。
- **连接不可复用**：commit 失败或 Schema 锁释放失败后 `connectionSuspended=true`，此后所有公开数据库入口（`get`/`list`/`audit`/`deleteTask`/`deleteTasksWithPrefix`/`resetDataIfTestDb`/`repairSchemaIfMissing` 以及走 `tx()` 的 register/claim/complete/fail/cancel/recoverExpired）统一经 `ensureConnectionUsable()` 拒绝执行，需要重新建立实例；`close()` 不受限制，始终允许释放资源。
- **结构校验**：`verifySchema()` 按 `SCHEMA_COLUMNS`/`SCHEMA_INDEXES` 逐项比对表、列类型/NULL/默认值（null 表示无默认值，多出也报错）、AUTO_INCREMENT 属性、索引名/列顺序/唯一性/BTREE 类型，偏离直接启动失败。
- **claim 优先级**：`PENDING` → 到退避时间的 `FAILED` → 过期 `RUNNING`。持续有 `PENDING` 时后两类可能被延后（饥饿风险）；业务若需要公平调度须另行轮询或统一按 `next_run_at_ms` 排序。
- **事务边界**：业务 SQL 只在 `tx()` 模板内执行，commit 由模板统一完成；1213/1205 回滚后重放整个事务（最多 3 次），其他失败回滚抛出；commit 失败不重放并标记连接异常（后续调用拒绝执行，需新建实例）。
- **溢出与边界**：`TaskSpec` 限制 `timeoutMs`/`retryBackoffMs` 不超过 `1L<<45`；`claim`/`fail`/`cancel` 的 token 与截止时间用 `Math.incrementExact`/`Math.addExact`，溢出直接拒绝写入。
- **recoverExpired**：单参数版等价 `batchSize=MAX_RECOVER_BATCH(100)`；返回值是本次**实际更新行数**，因 SKIP LOCKED 已被其他恢复者/claim 抢走的行不计入。
