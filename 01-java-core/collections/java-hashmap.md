---
title: HashMap 寻址与扩容
id: java-hashmap
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-map"]
tags: ["Java", "HashMap", "JDK21"]
estimated_hours: 4
---

# HashMap 寻址与扩容

## 1. 学习目标

按 JDK 21 解释 hash 扰动、桶寻址、容量取整、阈值扩容与树化条件；说清它为什么线程不安全。

## 2. 前置知识

`java-map`：[Map、Set 与业务去重](java-map.md)。

## 3. 核心概念

- **扰动函数**：`h ^ (h >>> 16)`，让高位参与低位寻址，减少低位相同导致的冲突。
- **寻址**：`(capacity - 1) & hash`，容量为 2 的幂时才等价于取模。
- **负载因子** 0.75：阈值 = 容量 × 0.75。
- **扩容**：容量翻倍，元素按高位决定原位或 `原位 + oldCap`。
- **树化**：单桶链表长度达到 8 且容量 ≥ 64 才转红黑树；退化阈值 6。

## 4. 底层原理

`HashMap` 用 `Node[] table` 存桶，桶内为链表或红黑树。`put` 时：计算扰动哈希 → `(n-1)&hash` 定位 → 比较哈希与 equals → 命中则覆盖 → 否则尾插 → 若长度达阈值则树化 → 总元素数达阈值则 `resize`。`resize` 分配两倍数组并重新分布，旧桶元素只可能落在原位或 `j + oldCap`。`tableSizeFor` 把构造参数向上取整到最近的 2 的幂。

**特别注意（容易答错的细节）**：桶内链表长度达到树化阈值 8 时，若当前容量 **< 64**，`HashMap` 会优先 `resize()` 扩容，而不是立即转红黑树（小表哈希冲突严重多半是容量太小，扩容量比上树更划算）；只有容量 ≥ 64 且链表长度 ≥ 8 才真正树化。所以「链表长度 8 就变红黑树」的说法不完整。

## 5. 执行流程

```mermaid
flowchart TD
    A[put k,v] --> B[hash = h ^ h>>>16]
    B --> C[桶 = n-1 & hash]
    C --> D{桶空?}
    D -->|是| E[新建 Node]
    D -->|否| F{哈希与 equals 匹配?}
    F -->|是| G[覆盖旧值]
    F -->|否| H[链表尾插/红黑树插入]
    H --> I{链表长度 ≥ 8 且容量 ≥ 64?}
    I -->|是| J[树化]
    E --> K{size > threshold?}
    G --> K
    J --> K
    K -->|是| L[resize: 容量翻倍, 元素重新分布]
```

## 6. 代码示例

[HashMapDemo.java](../examples/HashMapDemo.java)：验证扰动、位运算等价取模、`tableSizeFor`、阈值与多键取值。

```powershell
java 01-java-core/examples/HashMapDemo.java
```

## 7. 实战练习

手写一个简化 `MyHashMap`（数组 + 链表，不含红黑树）：支持 `put/get/remove/size`，容量 2 的幂，负载因子 0.75，触发扩容时按高位重新分布。写出"扩容后元素仍可查到"与"冲突键正确覆盖"的测试。

## 8. 常见问题

- 容量不是 2 的幂时 `(n-1)&hash` 会分布不均，所以构造时传 `new HashMap<>(expected / 0.75f + 1)`。
- JDK 7 头插在并发扩容下可能形成环；JDK 8+ 改尾插，但仍会丢数据、size 不准。
- `null` 键固定在桶 0，哈希按 0 处理。
- 树化阈值 8 与退化阈值 6 之间的差值是为了避免在边界反复转换。

## 9. 性能与风险

冲突严重时链表查询为 O(n)，树化为 O(log n)。不要在并发场景使用 `HashMap`；`ConcurrentHashMap` 见 `concurrency-map`。扩容有拷贝成本，已知规模时预设容量。

## 10. 面试问题

1. 容量为什么通常是 2 的幂？答题包含位运算等价取模与分布。
2. 扰动函数为什么要有 `>>> 16`？答题包含高位信息参与低位。
3. 扩容时元素怎么分配？答题包含高位决定原位或原位 + oldCap。
4. 为什么线程不安全？答题包含并发覆盖、扩容丢元素、size 不准。
5. 树化阈值为什么是 8？答题包含泊松分布接近常数、树化成本、退化阈值 6 防抖动。

## 11. 验收标准

示例通过；手写实现通过扩容/冲突/删除测试；能不看资料讲清 put 全流程与扩容分配。

## 12. 参考资料

- [JDK 21 HashMap 源码](https://github.com/openjdk/jdk21u/blob/master/src/java.base/share/classes/java/util/HashMap.java)
- [JDK 21 HashMap 文档](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashMap.html)