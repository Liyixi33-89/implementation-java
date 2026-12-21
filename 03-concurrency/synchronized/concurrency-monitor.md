---
title: synchronized 与监视器
id: concurrency-monitor
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["concurrency-jmm"]
tags: ["Java", "synchronized", "Monitor"]
estimated_hours: 4
---

# synchronized 与监视器

## 1. 学习目标

用 `synchronized` 实现互斥与可见性；理解可重入、`wait/notify` 的持有锁要求与 while 重检；知道阻塞线程处于 `BLOCKED` 状态；能区分对象锁与类锁。

## 2. 前置知识

`concurrency-jmm`：[JMM、happens-before 与 volatile](../volatile/concurrency-jmm.md)。

## 3. 核心概念

- **监视器（Monitor）**：每个对象关联一个锁；`synchronized` 进入获取、退出释放。
- **可重入**：同一线程可多次获取同一锁（持有计数）。
- **`wait/notify`**：必须在持有锁时调用；`wait` 释放锁并等待，被唤醒后重新竞争锁；条件判断用 `while`。
- **`BLOCKED`**：等待进入同步块的状态；`WAITING` 是调用了 `wait()`/`join()` 等。
- **对象锁 vs 类锁**：`synchronized(this)`/实例方法锁实例；`static synchronized` 锁 `Class` 对象。

## 4. 底层原理

synchronized 通过对象头的 Mark Word 记录锁状态；JDK 6 后引入锁升级（偏向 → 轻量 → 重量），无竞争时开销低。进入同步块插入 monitor enter，退出插入 monitor exit（异常路径也会释放）。`wait` 会释放锁并把线程放入等待队列；`notify/notifyAll` 移出等待队列到阻塞队列，再次竞争锁。`notifyAll` 更安全（避免只唤醒不满足条件的线程）。

## 5. 执行流程

进入同步块 → 尝试获取锁（失败则 BLOCKED）→ 持有锁执行 → 条件不满足则 `wait()`（释放锁并等待）→ 被 notify 后重新竞争锁 → 用 while 重检条件 → 执行完释放锁。

## 6. 代码示例

[MonitorDemo.java](../examples/MonitorDemo.java)：多线程自增验证互斥、可重入调用、`wait/notify` 条件等待、等待锁时 `BLOCKED` 状态。

```powershell
java 03-concurrency/examples/MonitorDemo.java
```

期望 `PASS MonitorDemo`。

## 7. 实战练习

1. `Counter` 用 `synchronized` 保证 4 线程各 5000 次自增结果正确；
2. 写重入：外层同步方法调用内层同步方法不死锁；
3. 用 `wait/notifyAll` 实现生产者-消费者，条件用 `while`；
4. 验证等待锁的线程状态为 `BLOCKED`；
5. 解释为什么 `notify` 可能"唤醒错人"，以及为什么用 `notifyAll`。

## 8. 常见问题

- 用 `if` 判断条件而不是 `while` → 虚假唤醒/错过条件。
- 在未持有锁时调用 `wait/notify` → `IllegalMonitorStateException`。
- 锁对象不一致（不同对象/不同类锁）→ 实际没有互斥。
- 锁住字符串常量或 `Integer` 缓存对象（共享全局锁，易死锁）。
- 在同步块内做耗时 IO/远程调用 → 锁持有过久。

## 9. 性能与风险

无竞争时 synchronized 开销很小（偏向锁/栈上锁已优化），不要用 `ReentrantLock` 的理由"只是更快"——见 `concurrency-aqs`。锁粒度要小但必须覆盖完整不变量；同步块内不能调用外部不可控代码。死锁常见于嵌套锁顺序不一致。

## 10. 面试问题

1. synchronized 怎么保证可见性？答：释放锁 happens-before 后续获取锁；内存屏障。
2. 锁升级流程？答：无竞争偏向/轻量，竞争激烈升级重量锁。
3. `wait` 与 `sleep` 的区别？答：wait 释放锁、sleep 不释放。
4. `BLOCKED` 与 `WAITING` 的区别？答：等锁 vs 等条件。
5. `notify` 与 `notifyAll`？答：唤醒一个 vs 全部，前者可能唤醒不满足条件的线程。

## 11. 验收标准

示例通过；独立练习覆盖互斥、可重入、wait/notify、BLOCKED；能解释锁与 happens-before。

## 12. 参考资料

- [JLS 21 synchronized](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.3.1.4)
- [JDK 21 Object.wait](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Object.html#wait--)