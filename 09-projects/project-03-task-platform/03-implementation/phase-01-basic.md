# 基础切片：任务模型与租约/fencing

已交付（零依赖，JDK 21）：`task.TaskModels`、`task.TaskScheduler`、`TaskLeaseDemo`。

## 交付内容

- **模型**：`TaskSpec`（taskId/handler/maxRetries/timeoutMs/retryBackoffMs）、`Task`（状态/`leaseToken`/`owner`/`leaseDeadlineMs`/`attempts`/`nextRunAtMs`）、`TaskView`、`ExecutionResult`（成功/可重试/不可重试）、`TaskHandler`/`TaskRegistry`。
- **状态机**：`PENDING → RUNNING → SUCCEEDED / FAILED → DEAD`；任意非终态可 `CANCELLED`。
- **租约与 fencing**：`claim` 递增 `leaseToken`；`complete`/`fail` 校验 `token + 租约有效`，旧 token 一律拒绝。
- **参数校验**：`taskId`/`handler` 非空、`maxRetries >= 0`、`timeoutMs > 0`、`retryBackoffMs >= 0`。

## Gate（已通过）

- `TaskLeaseDemo`：租约、fencing token、旧 worker 拒绝。
- `TaskModels` 自检：spec 校验（含负数退避拒绝）。
