# 性能与可靠性切片：并发互斥与恢复

已交付：并发/恢复专项测试（`TaskSchedulerTest`、`MysqlTaskSchedulerTest`）。

## 交付内容

- **单进程互斥**：20 线程同时 `claim` 同一任务 → 恰好 1 个赢家、token 只递增 1 次（`TaskSchedulerTest`）。
- **MySQL 多连接互斥**：20 个独立连接并发 claim 20 个任务 → 各拿 1 个、无重复（`MysqlTaskSchedulerTest`）。
- **恢复**：`recoverExpired` 过期租约标回 `FAILED`/`DEAD`；WAL 重放恢复状态；MySQL 重开连接状态仍在。
- **fencing**：旧 token / 过期租约提交 0 行被拒。
- **未做容量压测**：现有是并发正确性专项测试，不是 QPS/P99 容量压测；不填虚假数字。

## Gate（已通过）

- 并发互斥、过期恢复、旧 token 拒绝、重开连接一致。

## 仍未完成（planned）

- MQ 触发执行、多实例分布式部署（多 JVM 共享 MySQL 调度）、完整容量压测。
