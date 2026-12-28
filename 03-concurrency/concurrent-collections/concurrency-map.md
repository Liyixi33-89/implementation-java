---
title: ConcurrentHashMap
id: concurrency-map
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-hashmap", "concurrency-atomic"]
tags: ["Java", "ConcurrentHashMap", "并发集合"]
estimated_hours: 4
---

# ConcurrentHashMap

## 1. 学习目标

说清 JDK 8+ `ConcurrentHashMap` 的线程安全机制（CAS + synchronized 锁桶头）；正确使用 `merge`/`compute`/`putIfAbsent` 做原子更新；知道它不允许 null、迭代弱一致；能用它实现并发计数与库存扣减。

## 2. 前置知识

`java-hashmap`：[HashMap 寻址与扩容](../../01-java-core/collections/java-hashmap.md)；`concurrency-atomic`：[CAS 与原子类](../atomic/concurrency-atomic.md)。

## 3. 核心概念

- **线程安全**：`put` 用 CAS 尝试空桶，冲突时 `synchronized` 锁桶头，扩容协作。
- **原子方法**：`merge`/`compute`/`computeIfAbsent`/`replace` 对单个 key 原子。
- **null 禁止**：键和值都不允许 null（并发下 `get` 返回 null 无法区分"不存在"与"值为 null"）。
- **弱一致迭代**：遍历时可能看到已更新或未更新的数据，但不抛 `ConcurrentModificationException`。
- **复合操作**：先 `get` 再 `put` 非原子，必须用原子方法或锁。

## 4. 底层原理

JDK 8 抛弃分段锁，改用 `Node[] table` + CAS + `synchronized` 锁桶头；扩容时多线程可协助迁移（`TransferNode`）。`size()` 用 `CounterCell` 分段统计（近似值，并发更新时可能不精确）。

`computeIfAbsent` 的映射函数中**不要递归更新同一个 map**：JDK 的文档明确禁止修改映射函数所在的 map（同一递归调用会破坏内部状态），实际后果通常是 `IllegalStateException("Recursive update")`、`ConcurrentModificationException`、死循环或结果不符合预期——准确说是「递归更新行为未定义/抛异常」，不是必然死锁。

## 5. 执行流程

`put` → 计算 hash → 空桶 CAS 插入 → 冲突则锁桶头插入链表/红黑树 → 检查扩容。并发更新用 `merge(key, 1, Integer::sum)` 或 `compute` 保证原子。

## 6. 代码示例

[ConcurrentMapDemo.java](../examples/ConcurrentMapDemo.java)：4 线程并发 put 不同 key 大小正确、`merge` 并发计数、`computeIfAbsent` 只创建一次、`putIfAbsent` 不覆盖、null 键/值抛 NPE、`forEach` 汇总、`compute` 原子扣减库存恰好到 0。

```powershell
java 03-concurrency/examples/ConcurrentMapDemo.java
```

期望 `PASS ConcurrentMapDemo`。

## 7. 实战练习

1. 4 线程各写 1000 个不同 key，断言 size = 4000；
2. 4 线程各 5000 次 `merge("hot", 1, Integer::sum)`，断言 20000；
3. `computeIfAbsent` 并发 4 次只创建一次；
4. 断言 `put("x", null)` 抛 `NullPointerException`；
5. 用 `compute` 实现库存扣减，断言 120 次尝试恰好成功 100 次、库存为 0。

## 8. 常见问题

- 用 `get` 判空再 `put` → 竞态覆盖（应用 `putIfAbsent`/`compute`）。
- 在 `computeIfAbsent` 回调里再次修改同一 map → 违反契约：可能抛 `IllegalStateException("Recursive update")`/`ConcurrentModificationException`，或死循环/结果错误（不一定是死锁）。
- 认为迭代结果是强一致快照（实际弱一致）。
- 把 `ConcurrentHashMap` 的值当线程安全容器（值是普通 `ArrayList` 仍需同步）。
- `size()` 在并发下是近似值。

## 9. 性能与风险

读操作基本无锁，写锁粒度是桶；桶冲突严重会退化为链表（树化阈值 8）。高并发写热点 key 会竞争同一桶；计数热点用 `LongAdder` 更合适。大量 key 并发扩容有额外 CPU 开销。

## 10. 面试问题

1. JDK 8 ConcurrentHashMap 如何保证线程安全？答：CAS + synchronized 锁桶头。
2. 与 JDK 7 分段锁的区别？答：锁粒度从段到桶，支持并发扩容。
3. 为什么不允许 null？答：无法区分不存在与 null 值。
4. 哪些方法原子？答：`putIfAbsent`/`merge`/`compute` 等。
5. 迭代为什么弱一致？答：无全局锁，遍历期间可能被并发修改。

## 11. 验收标准

示例通过；独立练习覆盖并发计数、原子扣减、null 边界；能解释锁粒度与原子方法。

## 12. 参考资料

- [JDK 21 ConcurrentHashMap](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ConcurrentHashMap.html)
- [JLS 21 内存模型](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html)