---
title: LinkedHashMap 与 LRU
id: java-lru
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-map"]
tags: ["Java", "LinkedHashMap", "LRU"]
estimated_hours: 2
---

# LinkedHashMap 与 LRU

## 1. 学习目标

用 `LinkedHashMap(accessOrder=true)` + `removeEldestEntry` 实现有限容量 LRU；验证命中更新顺序、淘汰正确，并明确它不是线程安全的。

## 2. 前置知识

`java-map`：[Map、Set 与业务去重](java-map.md)。

## 3. 核心概念

- `LinkedHashMap` 维护链表：默认插入顺序；构造参数 `accessOrder=true` 时按**访问顺序**。
- `removeEldestEntry(Map.Entry)` 在每次插入后调用，返回 true 即淘汰最旧条目。
- LRU：最近最少使用；淘汰的是链表头（最久未访问）。
- **非线程安全**：并发读写会破坏结构，需要外部同步或其他并发方案。

## 4. 底层原理

`LinkedHashMap` 的 `Entry` 继承 `HashMap.Node` 并增加 `before/after` 指针。`accessOrder=true` 时 `get` 与 `put` 都会把节点移到链表尾（最近使用）；插入新节点后调用 `removeEldestEntry`，返回 true 时删除链表头。因此 `get` 是有副作用的读操作。

## 5. 执行流程

`get(k)` 命中 → 移到尾部（最近使用）；`put(k,v)` 新键 → 插入尾部 → 判断是否超容量 → 超则删头部；覆盖已存在键 → 值更新 + 移到尾部，容量不变。

## 6. 代码示例

[LruDemo.java](../examples/LruDemo.java)：容量 3 的 LRU，验证命中后顺序变化、插入第 4 个淘汰最久未用、覆盖不增容量、缺失返回 null、容量 0 拒绝。

```powershell
java 01-java-core/examples/LruDemo.java
```

期望输出 `PASS LruDemo`。

## 7. 实战练习

实现 `LruCache<K,V>`：
1. 容量 N 时插入 N+1 个，断言最旧被淘汰；
2. `get` 命中后断言顺序更新；
3. `put` 覆盖已有键断言容量不变；
4. 用 `ConcurrentHashMap` 或其他方式讨论并发替代方案（文字说明即可，不要求实现）；
5. 写一个单元测试风格的断言：容量为 0 抛 `IllegalArgumentException`。

## 8. 常见问题

- `accessOrder` 默认 false（插入顺序），不传 true 就不是 LRU。
- `get` 会修改链表顺序，因此并发调用 `get` 也不是线程安全的。
- `removeEldestEntry` 返回 true 的时机是"插入后"，不要在 `put` 前预先删。
- `LinkedHashMap` 允许 null 键/值（与 `HashMap` 一致）。
- 并发高时考虑 Caffeine（外部库，未引入需确认）或 `ConcurrentHashMap` + 手动淘汰。

## 9. 性能与风险

`get/put` 均摊 O(1)；`accessOrder=true` 时 `get` 需要调整链表指针，有少量额外开销。内存占用为每节点两个额外指针。并发下数据错乱风险高，不要把它当线程安全缓存。缓存容量过大可能占满堆内存（与 OOM 相关）。

## 10. 面试问题

1. `LinkedHashMap` 如何实现 LRU？答：accessOrder=true + removeEldestEntry。
2. 为什么 `accessOrder=true` 时 `get` 有副作用？答：get 会移动节点到尾部。
3. `LinkedHashMap` 是线程安全的吗？答：不是；get 也会改结构。
4. 如何实现线程安全 LRU？答：外部同步、`ConcurrentHashMap` + 手动淘汰、或 Caffeine。
5. 为什么不用 `ConcurrentHashMap` 直接做 LRU？答：没有全局访问顺序。

## 11. 验收标准

示例通过；独立练习覆盖命中顺序、淘汰、覆盖与容量校验；能说明为什么不是线程安全。

## 12. 参考资料

- [JDK 21 LinkedHashMap](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/LinkedHashMap.html)
- [JDK 21 Map.Entry](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.Entry.html)