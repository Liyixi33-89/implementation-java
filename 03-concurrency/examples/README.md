# 并发编程 / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [ThreadBasicsDemo](ThreadBasicsDemo.java) | concurrency-threads | 线程状态、中断、Callable/Future、ExecutionException |
| [JmmDemo](JmmDemo.java) | concurrency-jmm | volatile 可见性、start/join/CountDownLatch happens-before、final 发布 |
| [MonitorDemo](MonitorDemo.java) | concurrency-monitor | 互斥、可重入、wait/notify 守卫、BLOCKED 状态 |
| [AqsDemo](AqsDemo.java) | concurrency-aqs | 简化 AQS state+队列、可重入、tryLock 超时、公平队列 |
| [AtomicDemo](AtomicDemo.java) | concurrency-atomic | AtomicInteger、CAS、ABA 版本号、LongAdder |
| [BlockingQueueDemo](BlockingQueueDemo.java) | concurrency-queue | 有界 offer/poll 超时、生产消费者、不重复消费、优先级 |
| [ThreadPoolDemo](ThreadPoolDemo.java) | concurrency-thread-pool | 有界队列、核心/最大线程、拒绝、退出 |
| [VirtualThreadsDemo](VirtualThreadsDemo.java) | concurrency-virtual-threads | 每任务一个虚拟线程、下游并发许可、协作取消 |
| [CompletableFutureDemo](CompletableFutureDemo.java) | concurrency-future | apply/compose/combine/allOf、exceptionally/handle、orTimeout |
| [ConcurrentMapDemo](ConcurrentMapDemo.java) | concurrency-map | 并发 put、merge/compute、putIfAbsent、null 拒绝、原子扣减 |

JDK 21，直接运行 `java 03-concurrency/examples/AqsDemo.java`，或根目录 `python -B scripts/run_examples.py`。示例用锁存器与超时控制时序，不做性能压测。