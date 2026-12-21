---
title: Comparator 与有序集合
id: java-ordering
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-map"]
tags: ["Java", "Comparator", "TreeSet"]
estimated_hours: 2
---

# Comparator 与有序集合

## 1. 学习目标

用比较器链实现"金额降序 + 订单号升序"等稳定排序；避免用减法比较导致整型溢出；保证比较器与 `equals` 一致以免 `TreeSet` 行为反常。

## 2. 前置知识

`java-map`：[Map、Set 与业务去重](java-map.md)。

## 3. 核心概念

- `Comparator.comparing(...)` + `thenComparing(...)` 组合多级排序。
- 比较器必须满足自反、对称、传递；与 `equals` 一致时集合行为才符合直觉。
- 稳定排序：相等元素保留原始相对顺序。
- `TreeSet/TreeMap` 按比较器（或 `Comparable`）排序与判重，而不是按 `equals`。
- `Comparator.nullsFirst/nullsLast` 明确 null 语义。

## 4. 底层原理

比较器通过返回负数/零/正数表示顺序；`Collections.sort`/`List.sort` 为稳定排序（TimSort）。`TreeMap/TreeSet` 基于红黑树，每次 `compare` 决定左右分支，因此比较器返回 0 即被视为"同一个键"。`Integer.compare` 用位运算比较，不受溢出影响；`a - b` 在 `a` 为正极大、`b` 为负时溢出。

## 5. 执行流程

定义比较器 → `sort`/`sorted`/`TreeSet` 使用 → 相等判定时用比较器而非 equals；排序后若依赖字段可变，集合结构可能被破坏。

## 6. 代码示例

[OrderingDemo.java](../examples/OrderingDemo.java)：金额降序+单号升序、自反性、减法溢出反例与 `Integer.compare`、稳定排序、`TreeSet` 去重按比较器、`nullsFirst`。

```powershell
java 01-java-core/examples/OrderingDemo.java
```

期望输出 `PASS OrderingDemo`。

## 7. 实战练习

给定订单 `(orderNo, amount)`：
1. 实现"金额降序，同额按订单号升序"；
2. 用 `Integer.compare` 避免溢出，并写出反例说明 `a - b` 的问题；
3. 用相同比较器放入 `TreeSet`，验证重复订单号被去重；
4. 列表含 null 时用 `nullsFirst/nullsLast` 排序；
5. 说明比较器依赖的字段为什么不应可变。

## 8. 常见问题

- 用 `a - b` 比较整型会溢出（`Integer.MIN_VALUE`/`MAX_VALUE`）。
- 比较器与 `equals` 不一致时，`TreeSet` 可能"去重"出与 `HashSet` 不同的集合大小。
- 排序列为 null 会 NPE，需显式 `nullsFirst`。
- 降序用 `reversed()` 要放在 `thenComparing` 之前/之后的正确位置。
- `equals` 与 `compareTo` 语义不一致会让 `Set` 行为不可预期。

## 9. 性能与风险

排序 O(n log n)；比较器不应做耗时计算（如远程调用）或副作用。比较器链较长时可提前提取为常量 `static final` 复用。`TreeSet` 查询 O(log n)，比 `HashSet` 慢但有序。

## 10. 面试问题

1. 为什么比较器不能用减法？答：整型溢出导致顺序错误。
2. 稳定排序的意义与实现？答：相等元素保留相对顺序；TimSort。
3. `TreeSet` 如何去重？答：用比较器返回 0 判断，不由 equals 决定。
4. 比较器与 equals 不一致会怎样？答：集合语义不一致。
5. 多字段排序怎么写？答：`comparing().thenComparing()`，注意 reversed 位置。

## 11. 验收标准

示例通过；独立练习的溢出反例、稳定排序、TreeSet 一致性全部覆盖；能解释比较器与 equals 的关系。

## 12. 参考资料

- [JDK 21 Comparator](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Comparator.html)
- [JDK 21 TreeSet](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/TreeSet.html)