---
title: 线程状态与任务模型
id: concurrency-threads
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-oop"]
tags: ["Java", "Thread", "Future", "Interrupt"]
estimated_hours: 4
---

# 线程状态与任务模型

## 1. 学习目标

说清线程六个状态及转换；理解中断是协作式停止；能用 `Runnable`/`Callable`/`Future`/`ExecutorService` 表达任务；正确处理 `ExecutionException`；知道 `sleep` 不释放锁而 `wait` 会。

## 2. 前置知识

`java-oop`：[封装、继承与多态](../../01-java-core/oop/java-oop.md)。

## 3. 核心概念

- **六状态**：NEW、RUNNABLE、BLOCKED、WAITING、TIMED_WAITING、TERMINATED。
- **线程创建**：继承 `Thread` 或实现 `Runnable`；`Callable` 有返回值且可抛异常。
- **中断**：`interrupt()` 设置中断标志；阻塞方法抛 `InterruptedException` 并清除标志；是否停止由代码决定。
- **`Future`**：`get()` 阻塞取结果；异常包在 `ExecutionException`；`cancel()` 尝试取消。
- **`ExecutorService`**：线程池管理线程，避免每任务一个线程。

## 4. 底层原理

线程由 JVM 映射到操作系统线程，`start()` 后进入调度。`Thread.sleep`/`wait`/`join` 让出 CPU，进入等待状态；`synchronized` 竞争失败为 `BLOCKED`。中断是标志位机制，不是强制终止（`Thread.stop()` 已废弃因其不安全）。`Future.get` 在 `isDone()` 前阻塞；`ExecutorService.submit` 把异常保存到 `Future`，不调用 `get` 就永远不知道失败。

## 5. 执行流程

创建线程 → `start()` → RUNNABLE → 阻塞/等待 → 恢复 → TERMINATED。任务模型：提交 `Callable` → 返回 `Future` → `get(timeout)` → 拿到结果或异常；超时需要取消并考虑任务是否真的停止。

## 6. 代码示例

[ThreadBasicsDemo.java](../examples/ThreadBasicsDemo.java)：NEW/TIMED_WAITING/TERMINATED 状态、`interrupt()` 恢复中断标志、`Callable` 返回值与 `ExecutionException`、多任务汇总、原子计数器。

```powershell
java 03-concurrency/examples/ThreadBasicsDemo.java
```

期望 `PASS ThreadBasicsDemo`。

## 7. 实战练习

1. 起线程观察 NEW → TIMED_WAITING → TERMINATED；
2. 用 `interrupt()` 停止一个 `sleep` 线程，断言中断标志保留；
3. 提交有返回值的 `Callable`，断言结果；
4. 提交抛异常的任务，断言 `get` 抛 `ExecutionException` 且 `getCause` 是原异常；
5. 用 `ExecutorService` 执行 4 个任务并汇总结果，最后 `shutdownNow` 并 `awaitTermination`。

## 8. 常见问题

- 直接调 `run()` 而不是 `start()` → 在调用线程同步执行。
- 用 `Thread.stop` 或 `suspend`（已废弃，不安全）。
- `interrupt()` 后不恢复中断标志（`Thread.currentThread().interrupt()`）。
- `Future.get()` 不设超时 → 永久阻塞。
- 忽略 `ExecutionException` → 任务失败不可见。

## 9. 性能与风险

线程创建有成本，复用线程池；线程数过多导致上下文切换与内存压力（每线程有栈）。阻塞调用的超时与中断必须处理，否则线程泄漏。并发计数不能用普通 `int`（丢更新），要用原子类或锁。

## 10. 面试问题

1. 线程有哪几个状态？答：六状态。
2. 中断是强制停止吗？答：不是，协作式。
3. `Runnable` 与 `Callable` 区别？答：返回值与异常。
4. `ExecutorService.submit` 的异常如何拿到？答：`Future.get` 抛 `ExecutionException`。
5. `shutdown` 与 `shutdownNow` 的区别？答：是否中断运行中任务并返回未执行队列。

## 11. 验收标准

示例通过；独立练习覆盖状态、中断、Future 结果与异常；能解释线程池与线程创建成本。

## 12. 参考资料

- [JDK 21 Thread](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Thread.html)
- [JDK 21 ExecutorService](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ExecutorService.html)