# 并发追问与验收

使用 JDK 21，在仓库根目录运行 `python -B scripts/run_examples.py`。按题核对源码中的断言；一次通过不能证明所有线程交错正确，也不能推出吞吐量或延迟。

## 1. 读到 `ready == true` 就一定读得到业务数据吗？

- **原理追问**：在一次性发布中，写线程先写普通字段 `payload`，再写 `volatile ready = true`；读线程读到同一标志的这次写后再读 `payload`。由程序顺序、volatile 写读和传递性，写入 `payload` happens-before 读取。可见性不等于复合原子性，`volatile count++` 仍是读、改、写。见[JMM、happens-before 与 volatile](../../03-concurrency/volatile/concurrency-jmm.md)。
- **故障场景**：生产者先置 `ready` 再写数据，消费者可能在数据写入前读到初值；把标志改回普通字段或加 `sleep` 都不能建立所需的发布关系。应在写入数据后发布标志，或改用同一把锁等明确同步机制。
- **动手验证**：[JmmDemo.java](../../03-concurrency/examples/JmmDemo.java) 在读线程内读到 `ready` 后读取并返回普通字段 `payload`；主线程用限时 `Future.get` 拿到读线程的值或失败，而不是等待写线程后自己读取。独立练习（未提供实现）：改用只发布一次的不可变业务快照，检查读取结果和等待超时两条路径；不要求去掉 volatile 的对照必然失败。

## 2. `notifyAll()` 后，为什么仍要用 `while` 重检条件？

- **原理追问**：调用 `wait()` 或 `notifyAll()` 必须持有对应监视器；`wait()` 释放的是该监视器，返回前要重新获取它。`notifyAll()` 本身不释放锁，更不保证条件成立。见[synchronized 与监视器](../../03-concurrency/synchronized/concurrency-monitor.md)。
- **故障场景**：生产者只放入一个元素却唤醒两个消费者，后拿到锁的消费者可能发现元素已被取走；也可能发生虚假唤醒。应在同一监视器内读写条件，用 `while` 重检，满足条件才消费。
- **动手验证**：[MonitorDemo.java](../../03-concurrency/examples/MonitorDemo.java) 断言 4 个线程各自增 5 000 次后总数为 20 000，且在独立的争锁用例中观察到 `BLOCKED`。条件等待用例用了 `while`，但没有保证消费者先进入 `wait()`，也没有制造虚假唤醒。

## 3. `ConcurrentHashMap` 是线程安全的，为什么库存仍会超卖？

- **原理追问**：线程安全的 `get` 和 `put` 不能把「检查库存并扣减」合成一次原子操作。应在同一键的 `compute` 中完成判断和更新；若不变量跨键或跨资源，要用覆盖整个不变量的同步或事务机制，不能只靠单键原子性。见[ConcurrentHashMap](../../03-concurrency/concurrent-collections/concurrency-map.md)。
- **故障场景**：剩 1 件时，两个线程都读到 1，都写回 0 并返回成功。余额没变负也已超卖，所以不能只验库存非负，还要对照成功次数和库存差额。
- **动手验证**：[ConcurrentMapDemo.java](../../03-concurrency/examples/ConcurrentMapDemo.java) 从库存 100 开始，4 个线程各尝试扣减 30 次，断言成功恰好 100 次、余量为 0。这里只验证单 JVM 内的单键变化，不证明订单写入与扣减原子，也不验证请求重试的幂等性。

## 4. 线程池排队已满时，背压该怎样传到调用方？

- **原理追问**：运行中的 `ThreadPoolExecutor` 提交任务时先尝试增加核心 Worker，否则尝试入队并复查状态，入队失败才尝试扩到 `maximumPoolSize`，仍不能接收则拒绝。无界队列通常让最大线程数难以发挥作用；有界队列限制积压，但调用方还要处理拒绝或主动限流。见[线程池执行流程与拒绝策略](../../03-concurrency/thread-pool/concurrency-thread-pool.md)。
- **故障场景**：下游变慢、排队时间上升时，分别看队列等待、执行耗时、活跃线程与拒绝量，再检查下游容量。可用 `AbortPolicy` 显式拒绝并向上游报告过载；仅在提交线程可以执行任务时才考虑 `CallerRunsPolicy`，不要让网关的事件线程直接执行阻塞任务。
- **动手验证**：[ThreadPoolDemo.java](../../03-concurrency/examples/ThreadPoolDemo.java) 用锁存器固定 `core=1`、`max=2`、队列容量 1 的满载状态，断言两个任务已开始、一个在排队、第 4 个提交抛 `RejectedExecutionException`；解除等待后断言三项完成且线程池终止。这验证满载和退出行为，不是容量或性能测试。

## 5. Future 超时或取消后，底层任务真的停了吗？

- **原理追问**：`get(timeout)` 超时只结束本次等待，不改变任务状态；`orTimeout` 在超时先发生时使同一个 `CompletableFuture` 异常完成，但不会中断正在执行的任务。`CompletableFuture.cancel(true)` 不以中断停止计算；`FutureTask.cancel(true)` 会尝试中断已启动的任务，但实际退出仍依赖任务配合。见[CompletableFuture 与超时](../../03-concurrency/completable-future/concurrency-future.md)。
- **故障场景**：创建订单的调用超时，下游可能尚未执行、仍在执行或已经提交。把截止时间传给下游，分别观测调用方超时和任务退出；按原幂等键查结果或按约定安全重试，不能把取消当成回滚。
- **动手验证**：[CompletableFutureDemo.java](../../03-concurrency/examples/CompletableFutureDemo.java) 断言 `orTimeout(...).join()` 抛出的 `CompletionException` 以 `TimeoutException` 为原因，但不检查任务退出。独立练习（未提供实现）：用锁存器让两个任务各自在启动后等待放行，分别断言 `get` 超时时 Future 未完成、`cancel(true)` 成功后 `CompletableFuture` 已取消；放行前两项任务都未退出，放行后都应在时限内退出。给所有等待设时限，在 `finally` 放行并关闭线程池。对照 [VirtualThreadsDemo.java](../../03-concurrency/examples/VirtualThreadsDemo.java)，它另检查普通执行器 Future 的等待超时不结束任务，而取消可中断任务后能观察到退出；见 [JDK 21 虚拟线程](../../03-concurrency/virtual-threads/concurrency-virtual-threads.md)。
