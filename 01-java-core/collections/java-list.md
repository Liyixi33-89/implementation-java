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

选择 List 容器、正确删除元素、区分结构修改检测与线程安全，解释 ArrayList 与 LinkedList 的真实代价。

## 2. 前置知识

`java-oop`：[OOP 索引](../oop/README.md)。理解引用、方法重载、迭代。

## 3. 核心概念

ArrayList 用连续引用数组，LinkedList 用双向节点链；List 保留顺序并允许重复。增强 for 使用 Iterator，结构修改可触发 fail-fast 检查。

## 4. 底层原理

ArrayList 随机访问通常 O(1)，中间删除需移动后续元素。LinkedList 找到位置常需 O(n)，定位后的链接操作才是 O(1)。因此不能笼统说“链表插删总更快”。

fail-fast 是尽力发现错误，不是并发正确性保障；没有异常也不说明线程安全。

## 5. 执行流程

安全删除：获取 Iterator → next → 判断 → iterator.remove；或 `removeIf`。区分 `remove(int index)` 与 `remove(Object)`，删除 Integer 值时可用 `Integer.valueOf`。

## 6. 代码示例

[CollectionsDemo.java](../examples/CollectionsDemo.java) 演示遍历错误、Iterator/removeIf、重载与安全拷贝。

```powershell
java 01-java-core/examples/CollectionsDemo.java
```

只对确定的单线程反例做断言，不声称能复现所有并发错误。

## 7. 实战练习

给购物车 List 过滤数量小于等于零的项，保留原输入不变；输出按金额排序。覆盖空列表、重复项、全部被过滤与不可修改列表。

## 8. 常见问题

- 增强 for 内直接删除原容器可能触发 ConcurrentModificationException。
- `List.of` 不可结构修改，也不允许 null；不要拿它做可变购物车。
- 返回内部可变 List 会暴露状态；防御性拷贝不等于元素深拷贝。

## 9. 性能与风险

尾追加摊还成本与扩容峰值不同；删除密集时批量过滤比逐个移位更合适。大列表复制有内存代价，真实选型先测业务工作负载。

## 10. 面试问题

为什么 LinkedList 中间插入不一定更快？fail-fast 能防并发问题吗？remove(1) 到底删什么？解释定位成本、尽力检测和重载。

## 11. 验收标准

示例与独立练习通过，输入不被意外修改；能解释两种删除 API、复杂度与线程安全边界。记录证据再更新个人状态。

## 12. 参考资料

- [JDK 21 ArrayList](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ArrayList.html)
- [JDK 21 Iterator](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Iterator.html)
