# 并发测试任务

已使用 `CyclicBarrier` + `CountDownLatch`（5s/10s 超时，不用 `Thread.sleep` 猜测时序）完成并发实测：

1. **并发发布同一期望版本**：10 个 HTTP 线程同时 `PUT /configs/timeout`，`expectedVersion=2` → 恰好 **1 个成功（200）、9 个冲突（409）**，最终版本为 v3（[ConfigHttpServer.java](../code/cfg/ConfigHttpServer.java)）。
2. **版本单调性**：并发结束后 `GET` 读取版本为 v3，值与唯一成功者一致。

**边界**：单进程存储层内部锁串行 + 本地 WAL；多实例共享 MySQL 乐观锁（`UPDATE ... WHERE version = ?` 影响行数）仍待后续。
