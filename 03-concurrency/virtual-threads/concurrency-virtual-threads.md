---
title: JDK 21 虚拟线程与阻塞任务
id: concurrency-virtual-threads
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: medium
prerequisites: ["concurrency-threads", "concurrency-thread-pool"]
tags: ["Java", "JDK 21", "VirtualThread", "Semaphore"]
estimated_hours: 3
---

# JDK 21 虚拟线程与阻塞任务

## 1. 学习目标

- 画出虚拟线程从挂载到卸载、再恢复执行的过程，判断某个阻塞点是否会占用载体，并解释 JDK 21 和 JDK 24 的差异。
- 独立实现一任务一虚拟线程的阻塞调用入口，为下游设置并发预算与等待上限；用断言区分「没拿到许可」「调用者停止等待」「任务收到中断」。目标 L3。
- 给混合负载划分执行器：虚拟线程处理阻塞任务，有界执行器处理 CPU 密集任务。说明两边分别保护哪类资源。

## 2. 前置知识

- `concurrency-threads`：[线程状态与任务模型](../thread-basics/concurrency-threads.md)，先能解释 `Callable`、`Future` 和协作中断。
- `concurrency-thread-pool`：[线程池执行流程与拒绝策略](../thread-pool/concurrency-thread-pool.md)，先能解释有界队列、任务拒绝和执行器关闭。不清楚时先回到[起步诊断](../../00-overview/start-diagnostic.md)和前置练习。

## 3. 核心概念

- **平台线程**通常与操作系统线程一一对应；**虚拟线程**仍是 `Thread`，由 JVM 调度，不为每个虚拟线程长期独占一个操作系统线程。
- **载体线程（carrier）**是当前承载虚拟线程的平台线程。**挂载（mount）**是虚拟线程开始在载体上执行；**卸载（unmount）**后，载体可运行别的任务。**Pinning（钉住）**指虚拟线程当前不能卸载；如果此时阻塞，载体也被占住。
- **一任务一线程**与**下游并发上限**是两个决策。`Executors.newVirtualThreadPerTaskExecutor()` 每次提交创建新的虚拟线程，不复用工作线程，也不替调用方限制提交量。用 `Semaphore` 或等效准入控制限制在途的下游调用，不要靠池化虚拟线程限流。

## 4. 底层原理

JDK 21（JEP 444）正式提供虚拟线程，不需要预览参数。JVM 将多个虚拟线程调度到一组载体，默认使用独立的 `ForkJoinPool` 调度器，不是 `ForkJoinPool.commonPool()`。当虚拟线程实际等待支持卸载的操作，例如常规 JDK 阻塞式 Socket I/O 或基于 `LockSupport` 的 `Semaphore`、`CountDownLatch` 等待，且没有被钉住时，JVM 会卸载它；条件就绪后重新调度，未必挂载到原载体。在虚拟线程的任务内，`Thread.currentThread()` 返回该虚拟线程，而不是载体。

在 **JDK 21**，如果在 `synchronized` 方法或块内（持有监视器期间），或者在有 native 方法／外部函数的调用路径中阻塞，就可能因 pinning 无法卸载。长时间、频繁阻塞会耗尽可用载体，调度器不会因 pinning 自动扩容。与之不同，一些因 JDK 或操作系统实现而不能卸载的阻塞（例如部分文件 I/O）可能由调度器临时增加载体来补偿。短且不阻塞的临界区不需要因此改锁；持锁做慢 I/O 时，应先考虑能否在不破坏不变量的前提下把 I/O 移出临界区，不能移出时再评估 [ReentrantLock](../locks/concurrency-aqs.md)。换锁也不能消除业务互斥。

**JDK 24** 的 JEP 491 改变了 Java 监视器对载体的占用：竞争监视器、持有监视器时遇到可卸载的阻塞、`Object.wait()` 等待，通常不再因监视器而钉住载体。`synchronized` 的互斥语义不变；native／外部函数路径等仍可能 pin。不要用 JDK 24 的行为推断 JDK 21。

## 5. 执行流程

1. **入口**：限制在途请求数，设定端到端截止时间，再提交阻塞任务。等待准入占用总预算，不要让每一层都重新计时。
2. **准入**：任务在剩余预算内尝试获取下游许可。超时或中断且未获取许可时，不发起调用，也不释放并未取得的许可。
3. **执行**：拿到许可后，按剩余预算设置客户端超时并执行。同步调用实际退出、受保护的本地资源清理后，在 `finally` 归还许可；若委托给异步客户端，应在受保护操作实际结束时归还，而不是在外层调用者停止等待时归还。
4. **取消与恢复**：`Future.get(timeout)` 超时只结束这次等待。若任务不再需要，可对本例 `ExecutorService.submit` 返回的 `Future` 调用 `cancel(true)` 尝试中断。若写请求已经发出但没有收到结果，视为**结果未知**。重试使用同一幂等键并校验请求内容，由持有业务状态的服务查单、核对并在确认需要时补偿；不要把本地超时当作远端回滚。见[事务性幂等与请求指纹](../../07-distributed-system/idempotency/dist-idempotency.md)。

## 6. 代码示例

[VirtualThreadsDemo.java](../examples/VirtualThreadsDemo.java) 仅使用 JDK 21 标准库，无参数，不连接网络。从仓库根目录用源文件模式编译并运行：

```powershell
java --source 21 03-concurrency/examples/VirtualThreadsDemo.java
```

1. 顺序提交三个探针任务，检查每个任务都运行在虚拟线程上，且返回的 `Thread` 对象互不相同。
2. 两个调用占住两个许可，门闩确认下游已满再提交第三个调用。第三个调用使用零等待准入，应被拒绝；释放前两个任务后，新调用应能进入，峰值为两个，最终许可全部归还。
3. 任务进入可中断的等待路径后，对未放行的任务调用 `get(0, NANOSECONDS)`，断言超时但任务未结束。再调用 `cancel(true)`，分别断言 Future 已取消、任务捕获 `InterruptedException` 并走到退出路径；不能用 `isCancelled()` 代替任务侧证据。

最后一行应为 `PASS VirtualThreadsDemo: virtual thread per task, downstream limit, cooperative cancellation`；已用 JDK 21 通过 [统一示例检查](../../08-engineering/code-review/initial-validation.md)。等待均有上限，示例不观察载体，不测 pinning，也不测吞吐。

## 7. 实战练习

独立实现一个混合负载批处理器：输入为有限任务列表、下游并发预算和调用截止时间。阻塞调用交给虚拟线程；计算任务交给独立、有界的 CPU 执行器。输出区分成功、未获取许可的过载，以及已开始但等待超时的任务。用本地桩和门闩造出以下场景，不访问真实服务：

- 预算为 2，先让两个调用同时在途，再提交第三个；验证拒绝后仍能处理下一批。预算为 0 时在提交前拒绝配置。
- 预算为 1，分别让任务在获取许可前被取消、拿到许可后抛异常。两条路径都不得泄漏或多还许可；关闭时验证两个执行器都能在时限内退出。
- 增加一个正常的计算任务，验证它走独立的平台线程执行器。另写一段说明：如果模拟写请求确认丢失，如何用原幂等键查询最终结果、避免重做。

## 8. 常见问题

- 虚拟线程数量多，不代表 JDBC 连接、下游处理槽位或文件描述符变多；不要让大量任务无期限等待一个许可。
- 线程处于等待状态，并不证明载体已经卸载。JDK 21 可选本机诊断：在另一个有界的对照程序中，比较同一可中断等待放在 `synchronized` 内外的表现；用 JFR 的 `jdk.VirtualThreadPinned` 事件查看调用栈，或给 JDK 21 加 `-Djdk.tracePinnedThreads=full`。事件记录受阈值与阻塞路径影响，没有事件不能证明没有 pinning；JDK 24 不再使用该 JVM 属性。
- `cancel(true)` 是尝试中断，不是强制终止。任务应传播 `InterruptedException`，或在不能向上抛出时恢复中断标志并退出。客户端能否中止本地 I/O 要查其契约，远端仍可能继续处理。[`CompletableFuture.orTimeout()`](../completable-future/concurrency-future.md) 只改变阶段的完成结果；其 `cancel(true)` 也不通过中断驱动底层任务停止。

## 9. 性能与风险

虚拟线程适合大量任务主要在等待 I/O 的负载：可卸载的等待减少对载体的占用，但不会缩短单次下游调用。CPU 密集任务仍受可用核数限制；将其放到有界平台线程执行器可限制排队和并行度，但不能凭空增加或预留 CPU。线程虽轻量，任务、栈和 `ThreadLocal` 仍会占内存；应限制入口积压，并分别观测等待许可、实际执行、拒绝和超时。

进程内的 `Semaphore` 只限制该进程内受保护的调用。多实例的总量要按下游预算单独治理；即使本地连接已经释放，远端也可能仍在处理已发送的请求。压测应按实际负载、客户端与 JDK 版本测量；本示例的并发预算是测试输入，不是容量或性能结论。

## 10. 面试问题

1. **原理追问**：两个虚拟线程能否先后挂载在同一载体？答：能，前一线程退出或卸载后，载体可以运行另一个虚拟线程；原线程恢复执行时也可能换载体。
2. **故障场景**：换虚拟线程后可用载体少而 CPU 不高，怎么查？答：先区分下游饱和与载体被阻塞，再按 JDK 版本查 pinning 事件和栈；JDK 21 重点排查持锁慢 I/O、native 调用，不要先盲目加线程。
3. **边界场景**：调用者已超时，能否立即释放下游许可并重试写请求？答：只有受保护的实际本地工作结束才归还许可；结果未知时先按幂等键查询核对，再按业务规则恢复。
4. **设计取舍**：为什么不建一个固定大小的虚拟线程池？答：虚拟线程应对应任务，限制具体下游并发应按资源设置；CPU 负载则另用有界执行器控制。

## 11. 验收标准

- 实际运行示例，得到三个场景的断言与 `PASS`；能说明为什么门闩只能证明程序约定的阶段，不能证明载体已卸载。
- 独立完成第 7 节，验证正常、过载、非法配置、重复批次、异常、中断和有界关闭；能讲清本地清理、远端结果未知与恢复责任，才满足 L3 目标。
- 记录 JDK 版本、命令、退出码、真实输出、独立测试及口头追问证据，按[学习进度](../../00-overview/learning-progress.md)规则登记；示例通过不等于个人验收通过。

## 12. 参考资料

- [OpenJDK JEP 444：Virtual Threads（JDK 21）](https://openjdk.org/jeps/444)
- [OpenJDK JEP 491：Synchronize Virtual Threads without Pinning（JDK 24）](https://openjdk.org/jeps/491)
- [JDK 21 Executors](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Executors.html)
- [JDK 21 Semaphore](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Semaphore.html)
- [JDK 21 Future](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Future.html)
