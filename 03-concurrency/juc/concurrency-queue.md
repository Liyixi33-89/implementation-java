---
title: BlockingQueue 与资源边界
id: concurrency-queue
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["concurrency-monitor", "java-list"]
tags: ["Java", "BlockingQueue", "ProducerConsumer"]
estimated_hours: 4
---

# BlockingQueue 与资源边界

## 1. 学习目标

用有界 `BlockingQueue` 实现生产者-消费者；说清 `put/offer/poll/take` 的阻塞与超时语义；理解队列容量如何成为资源边界（背压）；知道 `ArrayBlockingQueue`/`LinkedBlockingQueue`/`PriorityBlockingQueue` 的差异。

## 2. 前置知识

`concurrency-monitor`：[synchronized 与监视器](../synchronized/concurrency-monitor.md)；`java-list`：[List 与安全遍历](../../01-java-core/collections/java-list.md)。

## 3. 核心概念

- **阻塞队列**：队列满时入队阻塞/返回 false；队列空时出队阻塞/返回 null。
- **`put`**：满则阻塞；**`offer(e, timeout, unit)`**：满则等超时；**`offer(e)`**：满立即 false。
- **`take`**：空则阻塞；**`poll(timeout, unit)`**：空则等超时；**`poll()`**：空立即 null。
- **有界 vs 无界**：有界提供背压，防止内存无限增长；无界（`LinkedBlockingQueue` 默认）有 OOM 风险。
- **`PriorityBlockingQueue`**：按优先级出队，不是 FIFO。

## 4. 底层原理

`ArrayBlockingQueue` 用数组 + 一把锁 + 两个条件（notFull/notEmpty）；`LinkedBlockingQueue` 用链表 + 两把锁（putLock/takeLock）提高吞吐。阻塞通过 `Condition.await/signal` 实现，中断会抛 `InterruptedException`。容量是背压核心：队列满时生产者被阻塞/拒绝，从而让上游降速。

## 5. 执行流程

生产者 `put` → 队列满则等待 `notFull` → 放入并 `signal notEmpty`；消费者 `take` → 队列空则等待 `notEmpty` → 取出并 `signal notFull`。超时版本在等待超时后返回 false/null。

## 6. 代码示例

[BlockingQueueDemo.java](../examples/BlockingQueueDemo.java)：有界队列 `offer` 满返回 false、`offer` 带超时、`poll` 空超时返回 null、2 生产者 2 消费者总量守恒、多消费者不重复消费、`PriorityBlockingQueue` 按优先级。

```powershell
java 03-concurrency/examples/BlockingQueueDemo.java
```

期望 `PASS BlockingQueueDemo`。

## 7. 实战练习

1. 容量 2 的 `ArrayBlockingQueue`：放满后 `offer` 返回 false、`offer(3, 100ms)` 超时；
2. 空队列 `poll(50, ms)` 返回 null；
3. 2 生产者各 100 项 + 2 消费者，断言消费总数 = 200 且队列清空；
4. 4 消费者并发消费 1000 项，断言每项只消费一次；
5. `PriorityBlockingQueue` 按优先级出队。

## 8. 常见问题

- 用无界队列导致内存溢出（背压缺失）。
- 消费者退出条件写错（队列空但生产者还在）→ 提前退出丢数据。
- 忘记处理 `InterruptedException`（要恢复中断标志）。
- 用 `poll()` 返回 null 判断"没有数据"与"生产者已结束"混在一起。
- 队列元素可变对象被消费者修改影响其他消费者。

## 9. 性能与风险

有界队列容量要压测；队列太长增加延迟与内存，太短导致频繁阻塞/拒绝。`ArrayBlockingQueue` 一把锁在高并发下竞争；`LinkedBlockingQueue` 两把锁但节点分配有开销。消费者数量与队列容量共同决定吞吐与背压点。

## 10. 面试问题

1. `put` 与 `offer` 的区别？答：阻塞 vs 立即返回/带超时。
2. 有界与无界队列的取舍？答：背压 vs OOM 风险。
3. 生产者-消费者如何优雅停止？答：毒丸/中断 + 超时轮询 + 完成标志。
4. `ArrayBlockingQueue` 与 `LinkedBlockingQueue` 的区别？答：数组/单锁 vs 链表/双锁。
5. 如何保证每个元素只被消费一次？答：队列本身线程安全 + 每个元素只取一次。

## 11. 验收标准

示例通过；独立练习覆盖容量、超时、总量守恒、不重复消费；能解释背压。

## 12. 参考资料

- [JDK 21 BlockingQueue](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/BlockingQueue.html)
- [JDK 21 ArrayBlockingQueue](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ArrayBlockingQueue.html)