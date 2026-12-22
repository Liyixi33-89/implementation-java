---
title: AQS 与 ReentrantLock
id: concurrency-aqs
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["concurrency-monitor"]
tags: ["Java", "AQS", "ReentrantLock"]
estimated_hours: 4
---

# AQS 与 ReentrantLock

## 1. 学习目标

说清 AQS 的 `state`、等待队列与 acquire/release 流程；用 `ReentrantLock` 实现可重入互斥、可中断/超时获取、公平与非公平；知道它相比 `synchronized` 的取舍。

## 2. 前置知识

`concurrency-monitor`：[synchronized 与监视器](../synchronized/concurrency-monitor.md)。

## 3. 核心概念

- **AQS**：`AbstractQueuedSynchronizer`，`volatile int state` + CLH 变体队列。
- **独占锁**：`acquire` 尝试 CAS 设置 state，失败入队 park；`release` 释放并唤醒后继。
- **共享模式**：`Semaphore`/`CountDownLatch` 用 `tryAcquireShared`。
- **`ReentrantLock`**：`state` 记录重入次数 + `exclusiveOwnerThread`；支持公平/非公平、`tryLock`、可中断。
- **公平锁**：新线程不插队；非公平锁优先让新线程尝试，吞吐更高但可能饥饿。

## 4. 底层原理

`ReentrantLock` 继承 AQS 的 `Sync`，`tryAcquire` 用 CAS 更新 state：首次 0→1 并记录持有线程；重入则 state 递增。获取失败时线程包装为 Node 入队，通过 `LockSupport.park` 阻塞；释放时 `unpark` 后继，后继重新尝试。非公平锁在 `acquire` 开头先尝试抢一次，减少上下文切换；公平锁检查队列是否有人。AQS 还提供 `ConditionObject`（await/signal），等价于 `wait/notify` 但支持多个条件队列。

## 5. 执行流程

`lock()` → `tryAcquire`（CAS state 0→1 或重入递增）→ 失败入队并 park → 前驱释放时 unpark → 重新竞争 → 成功后执行临界区 → `unlock()`（state 递减到 0 并唤醒后继）。

## 6. 代码示例

[AqsDemo.java](../examples/AqsDemo.java)：简化 AQS（state + 队列）实现互斥、`ReentrantLock` 可重入计数、`tryLock` 带超时失败/成功、公平锁标记与等待队列。

```powershell
java 03-concurrency/examples/AqsDemo.java
```

期望 `PASS AqsDemo`。自研锁用于理解语义，生产用 JDK 实现。

## 7. 实战练习

1. 用自研 `state + 队列` 锁保证 4 线程各 2000 次自增正确；
2. 断言 `ReentrantLock` `getHoldCount()` 与重入次数一致；
3. 持锁线程 sleep 时，另一线程 `tryLock(100ms)` 返回 false；
4. 锁释放后 `tryLock(2s)` 成功；
5. 说明公平锁与非公平锁的取舍（吞吐 vs 饥饿）。

## 8. 常见问题

- `lock()` 后忘记在 `finally` 中 `unlock()` → 死锁。
- 非公平锁不保证先到先得，可能饥饿。
- 条件变量必须用 `Condition.await/signal` 且持有锁。
- `tryLock` 无超时版本可能立刻返回 false，超时版本才会等。
- 中断等待中的锁：`lockInterruptibly()` 会抛 `InterruptedException`。

## 9. 性能与风险

无竞争时 `synchronized` 有偏向/轻量优化，不必为"更快"换 `ReentrantLock`；需要 `tryLock`、可中断、公平、多条件时才用。锁持有时间要短，避免在锁内做 IO/远程调用。死锁排查见线程 dump。

## 10. 面试问题

1. AQS 的核心组成？答：state、CLH 队列、tryAcquire/tryRelease 模板方法。
2. AQS 独占与共享模式的区别？答：一个线程持有 vs 多个可同时获取。
3. `ReentrantLock` 如何实现可重入？答：state 计数 + 持有线程。
4. 公平与非公平锁的差异？答：是否允许插队；吞吐与公平取舍。
5. `ReentrantLock` 与 `synchronized` 怎么选？答：需要高级特性才用前者。

## 11. 验收标准

示例通过；独立练习覆盖互斥、重入、超时与公平队列；能口头讲清 acquire/release 流程。

## 12. 参考资料

- [JDK 21 AbstractQueuedSynchronizer](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/AbstractQueuedSynchronizer.html)
- [JDK 21 ReentrantLock](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/ReentrantLock.html)