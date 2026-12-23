# 并发测试任务

应用层与 HTTP 层都用 `CyclicBarrier` 对齐并发起点，用 `CountDownLatch` 或 `Future.get` 限时等待结果，不靠 `Thread.sleep` 猜测顺序。从仓库根目录运行 `python -B scripts/run_examples.py`。

| 场景 | 断言 | 代码 |
| --- | --- | --- |
| 应用层超卖检查 | 20 个请求抢 5 件：5 次成功、15 次 `INSUFFICIENT_STOCK`，最终 `available=0, locked=5` | [OrderApplication](../code/order/application/OrderApplication.java) |
| HTTP 支付与取消竞争 | 两个请求同时提交，同一订单必须恰好一个返回 200、一个返回 409。支付成功则可用库存 18，取消成功则释放 2 件，可用库存 20 | [OrderHttpServer](../code/order/interfaces/OrderHttpServer.java) |
| HTTP 并发抢购 | 先核对库存是否与赢家一致，再发 30 个请求。支付获胜时应为 18 次 201、12 次 422；取消获胜时应为 20 次 201、10 次 422。最终可用库存为 0，对账通过 | [OrderHttpServer](../code/order/interfaces/OrderHttpServer.java) |

表中的两种 HTTP 分支是测试预期；单轮竞争只发生其中一种，整套示例通过不代表两种调度结果都已分别出现。应用层和 HTTP 端到端测试在同一 JVM 内运行，HTTP 用本地 WAL 文件；不验证跨进程共享持久层、真实 InnoDB/Redis 锁语义或生产容量。
