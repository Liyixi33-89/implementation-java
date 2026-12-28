# 业务状态切片：重试退避、取消与执行者

已交付：`task.TaskScheduler`（重试/取消/恢复）、`task.TaskWorker`。

## 交付内容

- **重试与 DEAD**：可重试失败且 `attempts <= maxRetries` → `FAILED` + `nextRunAtMs = now + retryBackoffMs`（退避期内不可抢占）；超过上限 → `DEAD`。
- **取消**：终态不可取消；取消使在途 token 失效（`leaseToken+1`），旧执行者提交被拒。
- **超时抢占**：租约过期的 `RUNNING` 可被新 worker 抢占（token 递增）；旧 token 提交被拒。
- **执行者 `TaskWorker`**：`pollOnce()` 领取 → 调 handler → **提交时重新取时间**（引入 `TimeSource`）；`pollOnce(long nowMs)` 是确定性测试入口（领取/提交同一逻辑时间）。
- **过期恢复**：`recoverExpired(now)` 把过期 `RUNNING` 标回 `FAILED`（可重试）或 `DEAD`（超上限）。

## Gate（已通过）

- 任务取消与超时抢占竞争只有合法赢家；重复动作不重复执行；旧 token 被拒绝。
- 证据：`TaskSchedulerTest`（lease/fencing、重试、取消、超时抢占、20 线程互斥、恢复、WAL 重放）、`TaskWorker`（可控时钟租约超时被拒）。
