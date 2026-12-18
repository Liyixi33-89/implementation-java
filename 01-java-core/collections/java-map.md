---
title: Map、Set 与业务去重
id: java-map
category: java-core
level: foundation
content_status: reviewed
verification: unverified
priority: high
prerequisites: ["java-equality"]
tags: ["Java", "HashMap", "Map", "Set"]
estimated_hours: 3
---

# Map、Set 与业务去重

## 1. 学习目标

能用 `merge`/`putIfAbsent`/`computeIfAbsent` 做计数与缓存；区分"重复键静默覆盖"与"显式检测冲突"；知道 `HashMap` 的 null 语义与不可变视图。

## 2. 前置知识

`java-equality`：[equals 与 hashCode 契约](../oop/java-equality.md)。

## 3. 核心概念

- `Map` 键唯一；`Set` 基于 `Map` 的键实现去重。
- `put` 会覆盖旧值；`putIfAbsent` 只在缺失时写入并返回旧值。
- `merge(key, value, remapping)` 适合计数与累加。
- `computeIfAbsent` 适合"缺则创建"。
- `HashMap` 允许一个 `null` 键与多个 `null` 值；`Map.of`、`Map.copyOf` 不允许 null。

## 4. 底层原理

`HashMap` 查找先比较哈希再比较 equals；`Map.copyOf` 返回不可修改视图并防御性复制；`TreeSet` 依赖 `compareTo/Comparator` 而非哈希，元素按顺序存放。

## 5. 执行流程

查键 → 计算哈希定位桶 → equals 比较 → 命中返回/未命中插入；重复键时 `put` 覆盖、`putIfAbsent` 保留旧值并返回它。

## 6. 代码示例

[MapDemo.java](../examples/MapDemo.java)：merge 统计、putIfAbsent 冲突检测、null 语义、不可变视图、TreeSet 排序。

```powershell
java 01-java-core/examples/MapDemo.java
```

## 7. 实战练习

实现"订单去重与冲突检测"：输入一批 `(orderNo, amount)`，重复 `orderNo` 且金额不同必须报错并指出两个值；相同金额允许跳过。输出唯一订单数与总金额。

## 8. 常见问题

- `map.get(k) == null` 无法区分"键不存在"与"键存在值为 null"，用 `containsKey`。
- `computeIfAbsent` 的映射函数里不要修改同一个 Map，可能触发 `ConcurrentModificationException`。
- `HashMap` 遍历顺序不保证稳定，需要顺序用 `LinkedHashMap`。
- 并发场景使用 `HashMap` 会导致数据错乱，`ConcurrentHashMap` 见 `concurrency-map`。

## 9. 性能与风险

`HashMap` 初始容量过小会多次扩容；已知规模时预设容量（考虑负载因子 0.75）。`TreeSet/TreeMap` 每次操作 O(log n)，不要用于只需去重的场景。

## 10. 面试问题

1. `get == null` 有什么坑？答题包含 null 值与 containsKey。
2. `putIfAbsent` 与 `put` 的区别？答题包含返回旧值、不覆盖。
3. `HashMap`、`LinkedHashMap`、`TreeMap` 何时选哪个？答题包含顺序、复杂度、null 支持。
4. `Map.copyOf` 与直接返回内部 Map 的差别？答题包含外部修改风险。

## 11. 验收标准

示例通过；独立练习覆盖重复键金额相同/不同与空输入；能解释 null 语义。

## 12. 参考资料

- [JDK 21 Map](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.html)
- [JDK 21 HashMap](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashMap.html)