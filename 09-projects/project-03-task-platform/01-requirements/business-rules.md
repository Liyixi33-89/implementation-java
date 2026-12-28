# 业务规则

## 任务注册

- **幂等**：同 `taskId` 同 spec（handler/maxRetries/timeoutMs/retryBackoffMs）重复注册复用（201）；同 `taskId` 异 spec 冲突（409 `TASK_CONFLICT`）。
- **参数校验**：`taskId`/`handler` 非空；`maxRetries >= 0`；`timeoutMs > 0`；`retryBackoffMs >= 0`（0 = 立即重试）。

## 状态机与租约（fencing）

- 状态：`PENDING → RUNNING → SUCCEEDED / FAILED → DEAD`；任意非终态可 `CANCELLED`。
- **抢占**：仅 `PENDING`（到 `nextRunAtMs`）、`FAILED`（到退避时间）、`RUNNING` 且租约过期可被抢占；每次抢占 `leaseToken + 1`。
- **提交校验**：`complete`/`fail` 必须 `status=RUNNING` 且 `leaseToken` 匹配且 `now < leaseDeadlineMs`；旧 token / 过期租约一律拒绝（MySQL 条件更新 0 行 → false）。
- **时间语义**：租约按**提交时刻**判定（`pollOnce()` 提交时重新取时间）；`pollOnce(long nowMs)` 是确定性测试入口（领取/提交同一逻辑时间），不是生产执行入口。
- **取消**：终态不可取消；取消使在途 token 失效（`leaseToken+1`）。

## 重试与恢复

- 可重试失败且 `attempts <= maxRetries` → `FAILED` + `nextRunAtMs = now + retryBackoffMs`；否则 `DEAD`。
- `recoverExpired(now)`：租约过期的 `RUNNING` 标回 `FAILED`（可重试）或 `DEAD`（超上限）。

## 并发与多实例

- WAL 版 `TaskScheduler`：单进程内部锁串行（零依赖测试）。
- MySQL 版 `MysqlTaskScheduler`：`FOR UPDATE SKIP LOCKED` 抢占（多连接/多实例各拿不同任务、不重复、不阻塞）；索引 `idx_task_claimable(status, next_run_at_ms)` / `idx_task_lease(status, lease_deadline_ms)`，`ORDER BY` 只用索引列（避免 filesort 锁全表导致 SKIP LOCKED 失效）。
- 1213/1205 死锁/锁等待重试（有限次退避）。

## 不变量

- 同一任务同一时刻最多一个有效执行者；过期执行者不得提交结果；重复动作不重复执行。
- 规则变更需更新测试与技术决策，不允许只改状态字符串。
