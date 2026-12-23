# 并发测试任务

已使用 `CyclicBarrier` 与 `CountDownLatch`（5s 超时，不用 `Thread.sleep` 猜测）在应用层与真实 HTTP 入口两层执行并发竞争测试：

1. **高并发抢购库存守恒（应用层）**：20 个并发线程同时抢购 5 件 `hot-sku` → 实测恰好 **5 次成功、15 次 `INSUFFICIENT_STOCK`**，最终 `available=0, locked=5`（`OrderApplication.java`）。
2. **高并发抢购（真实 HTTP 入口）**：30 个并发 `HttpClient` 请求同时 POST `/api/orders` 抢购剩余 18 件库存 → 实测恰好 **18 次 HTTP 201、12 次 HTTP 422**（`OrderHttpServer.java`）。
3. **支付与取消并发竞争**：2 个并发线程通过 `CyclicBarrier` 同时向同一订单提交 `pay` 与 `cancel`（应用层与 HTTP 层各跑一轮）→ 实测 **1 个赢家（200）、1 个冲突（409 `STATE_CONFLICT`）**，结束后逐笔对账 0 差异。

**边界声明**：以上为单进程有界多线程 + 本地 WAL 文件并发实测；跨进程多实例共享 MySQL/Redis 锁竞争将在后续集成真实中间件后验证。
