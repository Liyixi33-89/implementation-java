---
title: Map、Set 与业务去重
id: java-map
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-equality"]
tags: ["Java", "HashMap", "Map", "Set"]
estimated_hours: 3
---

# Map、Set 与业务去重

## 1. 学习目标

熟练使用 `putIfAbsent`、`merge` 与 `computeIfAbsent` 实现统计、分组与防静默覆盖冲突检测；分清 `HashMap`、`LinkedHashMap` 与 `TreeMap` 的语义与有序性差异；正确处理 `null` 键/值语义与不可变快照。

## 2. 前置知识

`java-equality`：[equals 与 hashCode 契约](../oop/java-equality.md)。需要理解对象键的不可变性与哈希查找路径。

## 3. 核心概念

- **覆盖 vs 防重**：`put(k, v)` 直接用新值覆盖旧值；`putIfAbsent(k, v)` 仅在键缺失（或关联值为 `null`）时写入并返回既有旧值。
- **`merge(k, v, remapping)`**：键不存在或原值为 `null` 时直接放入 `v`，存在则用合并函数（如 `Integer::sum`）计算新值；若合并函数返回 `null` 则删除该键。
- **`computeIfAbsent(k, mappingFn)`**：延迟构造，“缺则按函数创建并写入”，适合分组 `Map<String, List<Order>>` 场景，避免每次先 `new ArrayList<>()` 浪费。
- **null 与不可变契约**：`HashMap`/`LinkedHashMap` 允许 1 个 `null` 键和多个 `null` 值；`TreeMap`（自然排序下）禁止 `null` 键；`Map.of`/`Map.copyOf` 严禁任何 `null` 键或值。

## 4. 底层原理

`HashSet`、`LinkedHashSet`、`TreeSet` 内部直接组合持有一个对应的 `Map` 实例，把集合元素作为键存入并将值统一指向一个共享哑元对象 `PRESENT`。因此 `Set` 的去重规则与并发/有序特征完全继承自底层 `Map`：`HashMap` 无序，$O(1)$ 查找；`LinkedHashMap` 在哈希节点基础上额外维护一条双向链表，可配置为**插入顺序**或**访问顺序**（`accessOrder=true` 即 LRU 缓存基础）；`TreeMap` 基于红黑树按照 `Comparable` 或构造传入的 `Comparator` 维持键有序，单次查找/插删复杂度为 $O(\log n)$，且其判等完全依据比较器返回 `0` 而非 `equals`（`BigDecimal("1.0")` 与 `"1.00"` 在 `TreeMap` 中会视为同一键，而 `HashMap` 中会视为两个键）。

## 5. 执行流程

1. 查键 → 计算键哈希定位桶（或红黑树比较路径）→ 确认是否已有关联值。
2. 若执行幂等冲突检测：调用 `old = map.putIfAbsent(key, value)`，判断 `old != null` 时核对 `old.equals(value)`，不一致则显式抛出业务冲突异常，不静默覆盖。
3. 若返回给外部只读使用：在边界用 `Map.copyOf(internalMap)` 生成防御性拷贝。

## 6. 代码示例

[MapDemo.java](../examples/MapDemo.java)：演示 `merge` 计数、`putIfAbsent` 识别同键不同值冲突、`HashMap` 与 `Map.of` 的 `null` 语义差异、不可变视图拦截修改以及 `TreeSet` 排序去重。

```powershell
java 01-java-core/examples/MapDemo.java
```

期望输出 `PASS MapDemo`。

## 7. 实战练习

实现“订单幂等批导入与冲突校验”：
- 输入一批 `(orderNo, amountCents)` 明细列表；
- 同一 `orderNo` 再次出现且金额完全一致时允许幂等跳过；若同一 `orderNo` 出现不同金额，必须立即报错并指出新旧两个金额；
- 输出唯一订单数量、按 `orderNo` 排序的订单列表以及总金额；覆盖空输入、`null` 明细与重复冲突边界。

## 8. 常见问题

- **用 `map.get(k) == null` 判断键是否存在**：无法区分“键不存在”与“键存在但值为 `null`”，需要显式区分时应调用 `containsKey(k)` 或避免在 `Map` 中存放 `null` 值。
- **在 `computeIfAbsent` 的计算函数中修改同一个 `HashMap`**：会改变 `modCount` 导致 JDK 9+ 直接抛出 `ConcurrentModificationException`（例如递归计算斐波那契/树路径时误入此坑）。
- **对含有 `null` 值的映射直接调用 `Map.copyOf`**：`Map.copyOf` 遇到任何 `null` 键或值都会立刻抛出 `NullPointerException`。
- **误以为 `HashMap` 插入少量整数键的遍历顺序就是确定的**：一旦发生扩容或改用字符串键，顺序即完全不可依赖；需要稳定顺序必须选用 `LinkedHashMap`。

## 9. 性能与风险

`HashMap` 负载因子默认 `0.75`，构造时若已知需放入 $N$ 个条目，传入初始容量应算作 `(int) Math.ceil(N / 0.75) + 1`（或直接用 JDK 19+ 新增的 `HashMap.newHashMap(N)` 静态工厂自动换算），否则默认容量 16 面对上万键会连续触发近十次扩容与全表 rehash。无需排序的纯粹去重切勿使用 `TreeSet`/`TreeMap`，以免把 $O(1)$ 变成 $O(\log n)$。多线程并发读写必须使用 `ConcurrentHashMap`。

## 10. 面试问题

1. `map.get(key) == null` 有什么语义盲区？为什么 `ConcurrentHashMap` 禁止 `null` 键和 `null` 值？
   - 答题要点：单线程下可能是键不存在或值为 `null`，可用 `containsKey` 区分；但在并发场景下，`get` 返回 `null` 后再调 `containsKey` 的间隙状态可能已被其他线程修改，无法保持判断原子性，因此 `ConcurrentHashMap` 从契约上彻底禁止 `null`。
2. `put`、`putIfAbsent`、`computeIfAbsent` 与 `merge` 各适合什么场景？
   - 答题要点：`put` 强制覆盖；`putIfAbsent` 适合非空值先占坑并返回旧值用于冲突核对；`computeIfAbsent` 延迟构造缺省容器避免空转分配；`merge` 适合原子累加计数或带逻辑合并。
3. `HashMap`、`LinkedHashMap`、`TreeMap` 的底层结构、有序性及选型依据？
   - 答题要点：数组+链表/红黑树（无序，$O(1)$）、哈希表+双向链表（插入/访问序，$O(1)$）、红黑树（按比较器有序，$O(\log n)$）。
4. 为什么不要在 `computeIfAbsent` 的 lambda 中再向同一个 `Map` 插入其他键？
   - 答题要点：破坏结构修改计数 `modCount`，在 `HashMap` 下抛 CME，而在 `ConcurrentHashMap` 下甚至可能导致同一桶位递归加锁死锁（自旋/阻塞）。

## 11. 验收标准

示例 `MapDemo.java` 通过；独立练习覆盖同值幂等、异值冲突报错与空输入边界；能清楚说明 `newHashMap` 容量估算和四种写入 API 的差异。

## 12. 参考资料

- [JDK 21 Map](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.html)
- [JDK 21 HashMap](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/HashMap.html)
