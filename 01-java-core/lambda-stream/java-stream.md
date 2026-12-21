---
title: Stream 聚合与收集
id: java-stream
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-lambda", "java-map"]
tags: ["Java", "Stream", "Collectors"]
estimated_hours: 3
---

# Stream 聚合与收集

## 1. 学习目标

用 Stream 完成过滤、聚合、分组与排序；对 `toMap` 的重复键必须显式给 merge 策略；保证不修改原始集合，结果不可变或按需拷贝。

## 2. 前置知识

`java-lambda`：[函数式接口与 Lambda](java-lambda.md)；`java-map`：[Map、Set 与业务去重](../collections/java-map.md)。

## 3. 核心概念

- **中间操作**：`filter/map/sorted/distinct/limit`，惰性执行。
- **终止操作**：`collect/count/toList`，触发执行。
- **`groupingBy`**：分组并配合下游收集器（`reducing`、`mapping`、`counting`）。
- **`toMap` 重复键**：不提供 merge 函数会抛 `IllegalStateException`；显式策略才安全。
- **不可变结果**：`Stream.toList()` 返回不可修改列表；`Collectors.toList()` 返回可变列表。

## 4. 底层原理

Stream 是管道：源 → 中间操作链 → 终止操作；中间操作惰性，数据按元素逐个流过链（不是每步都全量物化）。单次使用，终止后不可复用。并行 Stream（`parallelStream`）使用 `ForkJoinPool.commonPool`，不是默认选项。

## 5. 执行流程

集合 → `stream()` → filter/map → sorted（有状态操作，需缓冲） → collect → 新集合。聚合时 `groupingBy` 先分类再下游归约；`toMap` 用 `HashMap` 默认，重复键触发 merge。

## 6. 代码示例

[StreamDemo.java](../examples/StreamDemo.java)：按用户 `groupingBy + reducing` 汇总金额、先 filter 再聚合、`toMap` 重复键未处理会抛异常、显式 merge、排序去重 limit、原始集合不被修改、`toList()` 不可变。

```powershell
java 01-java-core/examples/StreamDemo.java
```

期望输出 `PASS StreamDemo`。

## 7. 实战练习

用订单集合 `(user, status, amount)` 完成：
1. 按用户汇总全部金额（`BigDecimal` 精度）；
2. 只汇总已支付；
3. 用 `toMap` 取"每个用户最后一笔订单金额"，重复键策略显式；
4. 按金额降序取前 2 个不同用户；
5. 断言原始集合未被修改。

## 8. 常见问题

- `toMap` 重复键不写 merge → `IllegalStateException`（业务上常见，必须显式处理）。
- `Collectors.toList()` 返回可变列表，`toList()` 不可变；需要修改时先 `new ArrayList<>(...)`。
- Stream 只能用一次，重复使用会抛 `IllegalStateException`。
- 在 Stream 里修改外部集合（`forEach(seen::add)`）是副作用，能避免就避免。
- `sorted()` 使用比较器时要注意溢出（见 `java-ordering`）。

## 9. 性能与风险

Stream 有少量管道开销，但通常可被 JIT 优化；不要为纯索引循环强行用 Stream。`parallelStream` 共享公共 ForkJoinPool，可能拖慢其他任务，也不适合阻塞 IO。大数据量时 `groupingBy` 的内存占用需评估。Stream 中的 `peek` 不适合作为业务副作用。

## 10. 面试问题

1. `groupingBy` 和 `toMap` 的区别与重复键处理？答：`groupingBy` 分组值可为列表/下游；`toMap` 必须处理重复键否则抛异常。
2. 中间操作与终止操作、惰性执行如何体现？答：不终止不执行。
3. `toList()` 和 `Collectors.toList()` 的差别？答：不可变 vs 可变。
4. 为什么不要滥用 `parallelStream`？答：共享池、阻塞任务、线程安全。
5. 如何在聚合中保持 `BigDecimal` 精度？答：用 `reducing(ZERO, ..., BigDecimal::add)`，不要转 double。

## 11. 验收标准

示例通过；独立练习的重复键策略显式且覆盖空用户；能说明原始集合为什么不被修改。

## 12. 参考资料

- [JDK 21 Stream](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/stream/Stream.html)
- [JDK 21 Collectors](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/stream/Collectors.html)