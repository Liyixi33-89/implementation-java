---
title: List 与安全遍历
id: java-list
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-oop"]
tags: ["Java", "ArrayList", "Iterator"]
estimated_hours: 3
---

# List 与安全遍历

## 1. 学习目标

依据访问、插删、内存局部性做出合理的 `List` 选型；掌握安全遍历删除元素的两种标准写法（`Iterator.remove` 与 `removeIf`）；区分 `modCount` 快速失败检测与并发线程安全边界；规避 `remove` 重载与 `subList` 视图陷阱。

## 2. 前置知识

`java-oop`：[封装、继承与多态](../oop/java-oop.md)。需理解对象引用、方法重载与接口抽象。

## 3. 核心概念

- **`ArrayList` vs `LinkedList`**：前者底层为连续 `Object[]` 数组，支持 $O(1)$ 随机索引定位，CPU 缓存局部性友好，尾插摊还 $O(1)$，每次扩容为原容量的 1.5 倍；后者为双向链表节点，定位第 $k$ 个元素需从头或尾遍历 $O(n)$，每个元素额外多出前后指针对象头内存开销。
- **快速失败（Fail-Fast）**：`ArrayList` 等非线程安全集合内部维护 `modCount` 修改计数器；创建 `Iterator` 时记录 `expectedModCount = modCount`，每次 `next`/`remove` 发现不一致立即抛出 `ConcurrentModificationException`。
- **不可变与只读视图**：`List.of(...)` 创建真不可变集合且禁止 `null`；`Collections.unmodifiableList(src)` 只是只读包装，原列表改动仍会穿透影响它；`Arrays.asList(...)` 返回固定长度视图，允许 `set` 但禁止 `add/remove`。

## 4. 底层原理

在真实工程中，很少有“已知持有节点引用、在链表中间直接插入”的场景，因此 `LinkedList` 在任意中间索引插删时往往要先花费 $O(n)$ 指针跳跃寻址，且链节点分散在堆上对 CPU L1/L2 缓存极不友好，绝大多数列表场景 `ArrayList` 综合表现明显更优（而队头队尾频繁出入队应选 `ArrayDeque` 而非 `LinkedList`）。遍历删除时，增强 `for` 循环在编译后会转为 `Iterator` 遍历；如果循环体里直接调用 `list.remove(item)`，集合 `modCount` 加一但迭代器的 `expectedModCount` 未同步更新，下一次 `next()` 立即报错（唯一例外是恰巧删掉倒数第二个元素使 `hasNext()` 直接返回 `false` 从而绕过检查——这种偶发不报错极其危险）。此外，`list.subList(from, to)` 返回的是原列表的切片视图（共用底层数组且绑定原 `modCount`），对原列表做结构修改会导致所有子视图失效并抛 CME。

## 5. 执行流程

1. 单线程就地过滤删除：获取 `Iterator` → `while (it.hasNext())` → 条件成立调用 `it.remove()`（或直接 `list.removeIf(predicate)`，单趟移动数组避免多次局部搬移，性能更佳）。
2. 构建不可变过滤结果（保留原列表不变）：使用 `stream().filter(...).toList()` 或新建目标列表收集后 `List.copyOf`。
3. 整数列表按值删除：显式调用 `list.remove(Integer.valueOf(val))`，避免编译器匹配到按索引删除的 `remove(int index)`。

## 6. 代码示例

[CollectionsDemo.java](../examples/CollectionsDemo.java)：演示增强 `for` 中直接删除触发 `ConcurrentModificationException`、`Iterator.remove` 与 `removeIf` 安全过滤、`remove(int)` 与 `remove(Object)` 重载陷阱以及防御性拷贝。

```powershell
java 01-java-core/examples/CollectionsDemo.java
```

只对确定性的单线程行为断言，不宣称 fail-fast 能捕获全部并发竞态。

## 7. 实战练习

实现购物车条目清洗器 `filterAndSort(List<CartItem> source)`：
- 过滤掉 `quantity <= 0` 的无效条目，且**保证调用方传入的 `source` 列表内容与顺序完全不被改变**；
- 结果按单项总价降序（同总价按 `sku` 字典序）返回不可修改列表；
- 覆盖测试边界：空列表、全部条目均不合法、含重复条目、以及传入 `List.of(...)` 不可变列表作为输入。

## 8. 常见问题

- **误以为“增强 for 删除倒数第二个元素没报错就安全”**：只是恰好让 `cursor == size` 跳过末轮 `next()` 检测，换个输入立刻崩溃。
- **使用 `Arrays.asList` 后直接调用 `add` 或 `remove`**：返回的是固定大小内部类视图，直接抛出 `UnsupportedOperationException`。
- **`Collections.unmodifiableList` 误当防御性拷贝**：若对外暴露前未用 `List.copyOf`，服务内部后续修改原列表会导致外部持有的视图一起变。
- **在多线程下依赖 `ConcurrentModificationException` 兜底安全**：fail-fast 仅做尽力而为检测，并发修改 `ArrayList` 仍会出现越界、元素丢失或覆盖为 `null`。多线程场景应显式加锁、`CopyOnWriteArrayList`（读多写极少）或并发队列。

## 9. 性能与风险

`ArrayList` 已知最终大致容量时可用 `new ArrayList<>(expectedSize)` 一次分配，避免反复 1.5 倍扩容数组拷贝；循环逐个 `remove(0)` 或多次 `it.remove()` 会带来多次元素左移，而 `list.removeIf(...)` 内部使用位图/双指针在 $O(n)$ 一次扫描完成就地紧缩。若元素本身是可变对象，即便做了 `List.copyOf` 集合外壳，元素内部字段仍可能被共享修改（浅拷贝边界）。

## 10. 面试问题

1. 为什么 `ArrayList` 绝大多数场景下比 `LinkedList` 更快？如果真要频繁头部增删选什么？
   - 答题要点：`ArrayList` 连续内存缓存行局部性高、无节点对象头/前后指针开销、随机访问 $O(1)$；`LinkedList` 中间插删寻址仍要 $O(n)$。队列或双端增删优先用基于循环数组的 `ArrayDeque`。
2. `ArrayList` 扩容机制是怎样的？多线程并发 `add` 会出现什么现象？
   - 答题要点：默认无参构造懒初始化为 0，首次添加扩为 10，之后按 `oldCapacity + (oldCapacity >> 1)` 即 1.5 倍扩容并用 `Arrays.copyOf` 复制；并发写入会发生 `elementData[size++]` 竞态覆盖、`size` 偏小、或刚好越界抛出 `ArrayIndexOutOfBoundsException`。
3. fail-fast 与 fail-safe 的区别是什么？
   - 答题要点：fail-fast（`ArrayList`/`HashMap`）检测 `modCount` 变化直接抛 CME；fail-safe（如 `CopyOnWriteArrayList`/`ConcurrentHashMap`）基于写时复制快照或弱一致迭代器，遍历时不抛 CME 但不保证看到遍历开始后的全部写入。
4. `list.remove(1)` 遇到 `List<Integer>` 时到底删谁？
   - 答题要点：Java 优先精确匹配基本类型重载 `remove(int index)` 而非装箱为 `Integer` 走 `remove(Object)`，因此会删掉索引 1 的元素；按值删除需写 `remove(Integer.valueOf(1))`。

## 11. 验收标准

示例与独立练习通过，能验证原输入不被修改；能说清两种安全删除方式、扩容倍增与 fail-fast 的线程安全边界。

## 12. 参考资料

- [JDK 21 ArrayList](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ArrayList.html)
- [JDK 21 ArrayDeque](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ArrayDeque.html)
