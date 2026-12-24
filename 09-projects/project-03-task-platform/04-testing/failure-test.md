# 故障测试任务

已逐点注入以下故障并验证恢复收敛（见 [TaskSchedulerTest.java](../code/task/TaskSchedulerTest.java)）：

1. **执行者宕机（租约过期，未提交结果）**：`claim` 后不回滚、不提交 → 租约到期 `recoverExpired` 将任务标回 `FAILED`（未超 `maxRetries`）或 `DEAD`（超过）→ 新执行者可重新抢占，`attempts` 递增。
2. **旧执行者迟到提交（fencing token）**：租约过期被新 worker 抢占后，旧 token 提交 `complete`/`fail` 被拒；新 token 在租约内提交成功。
3. **超时执行者提交**：租约已过期的 token 提交同样被拒（即使仍是当前 token）。
4. **重复提交 / 已成功再提交**：第二次 `complete` 被拒（状态非 RUNNING）。
5. **取消后旧执行者提交**：取消时递增 token，旧执行者提交被拒。
6. **WAL 重放恢复**：进程内关闭后重开同一 WAL 文件，任务状态、结果、错误、attempts、token 一致。

Gate 结论：每种失败都能从可恢复事实（租约截止 + token + WAL）判定状态并收敛，不猜测失败。

**边界**：故障通过时间参数与显式状态操作注入，未模拟真实进程强杀、掉电或跨节点网络分区。
