# 并发测试任务

已使用 `CountDownLatch`（屏障 + 5s/10s 超时，不用 `Thread.sleep` 猜测时序）完成并发实测：

1. **并发抢占互斥**：20 个线程同时 `claim` 同一任务 → 恰好 **1 个赢家**，`leaseToken` 只递增 1 次（[TaskSchedulerTest.java](../code/task/TaskSchedulerTest.java)）。
2. **并发注册同名任务**：10 个 HTTP 线程并发 `POST /tasks` 注册同一 `taskId` → 全部返回 201，调度器中**只创建 1 个任务**（[TaskHttpServer.java](../code/task/TaskHttpServer.java)）。

**边界**：以上为单进程内锁串行 + 本地 WAL 实测；多实例共享 MySQL 抢占（`FOR UPDATE SKIP LOCKED`）与跨进程幂等仍待后续。
