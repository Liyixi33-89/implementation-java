---
title: CAS 与原子类
id: concurrency-atomic
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["concurrency-jmm"]
tags: ["Java", "CAS", "Atomic"]
estimated_hours: 4
---

# CAS 与原子类

## 1. 学习目标

解释 CAS 的语义与三大问题（ABA、自旋开销、只能单个变量）；用 `AtomicInteger`/`AtomicReference`/`AtomicStampedReference` 解决并发出入与 ABA；知道 `LongAdder` 的分段累加思路。

## 2. 前置知识

`concurrency-jmm`：[JMM、happens-before 与 volatile](../volatile/concurrency-jmm.md)。

## 3. 核心概念

- **CAS**：`compareAndSwap(expected, update)` 原子比较并交换。
- **ABA**：值从 A→B→A，CAS 以为没变；用版本号（stamp）解决。
- **原子类**：`AtomicInteger/AtomicLong/AtomicReference/AtomicStampedReference`。
- **`LongAdder`**：分段累加（cell），高并发写吞吐高于 `AtomicLong`，读取 `sum()` 近似。
- **函数式原子更新**：`updateAndGet`/`getAndUpdate`/`compute`。

## 4. 底层原理

CAS 由 CPU 的原子指令（如 `lock cmpxchg`）实现；JVM 通过 `Unsafe`/`VarHandle` 暴露。失败时通常自旋重试，高竞争下自旋浪费 CPU。`AtomicStampedReference` 把值与版本号组成一对做 CAS。`LongAdder` 把计数分散到多个 cell，减少竞争，`sum()` 遍历汇总。`ConcurrentHashMap` 也依赖 CAS + synchronized 锁桶头。

## 5. 执行流程

读当前值 → 计算新值 → CAS（期望值匹配则写入并成功，否则重试）→ 成功返回。带版本号时同时比较值与 stamp。

## 6. 代码示例

[AtomicDemo.java](../examples/AtomicDemo.java)：`AtomicInteger` 并发自增、CAS 成功/失败、ABA 用 `AtomicStampedReference` 检测、`LongAdder` 汇总、`updateAndGet`、原子引用。

```powershell
java 03-concurrency/examples/AtomicDemo.java
```

期望 `PASS AtomicDemo`。

## 7. 实战练习

1. 4 线程各 5000 次 `incrementAndGet`，断言总计 20000；
2. CAS 成功与失败各一次，断言失败不改值；
3. 用 `AtomicStampedReference` 复现 ABA：A→B→A 后旧版本 CAS 失败、当前版本成功；
4. 用 `LongAdder` 并发计数并 `sumThenReset`；
5. 说明 CAS 在什么情况下会一直失败（高竞争）。

## 8. 常见问题

- 以为 `volatile` 能替代原子类（`++` 非原子）。
- 忽视 ABA：无锁栈/余额更新可能出错。
- 高竞争下 CAS 自旋空转，考虑分段或锁。
- `LongAdder.sum()` 不是强一致快照（并发更新中）。
- 复合操作（先检查后更新）必须用 `compute`/`updateAndGet` 或锁。

## 9. 性能与风险

无竞争时 CAS 快；高竞争下重试多、CPU 高。`LongAdder` 适合写多读少。原子引用只保证引用原子，对象内部字段仍可变（需不可变对象或额外同步）。`AtomicStampedReference` 有额外对象分配开销。

## 10. 面试问题

1. CAS 是什么？有什么问题？答：比较交换；ABA、自旋、单变量限制。
2. 如何解决 ABA？答：版本号/`AtomicStampedReference`。
3. `AtomicLong` 与 `LongAdder` 的区别？答：分段 vs 单点 CAS。
4. 为什么 `volatile` 不保证原子性？答：`++` 是读-改-写多步。
5. `ConcurrentHashMap` 为什么快？答：CAS + 锁桶头 + 减小锁粒度。

## 11. 验收标准

示例通过；独立练习覆盖并发计数、CAS 失败、ABA；能解释自旋开销与分段。

## 12. 参考资料

- [JDK 21 java.util.concurrent.atomic](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/package-summary.html)
- [JDK 21 AtomicStampedReference](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicStampedReference.html)