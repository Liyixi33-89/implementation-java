---
title: 不可变对象与 record
id: java-records
category: java-core
level: foundation
content_status: reviewed
verification: unverified
priority: high
prerequisites: ["java-equality"]
tags: ["Java", "record", "不可变"]
estimated_hours: 2
---

# 不可变对象与 record

## 1. 学习目标

用 `record` 定义值对象，正确使用紧凑构造器做校验与防御性拷贝；能识别"浅不可变"带来的风险。

## 2. 前置知识

`java-equality`：[equals 与 hashCode 契约](java-equality.md)。

## 3. 核心概念

- `record` 自动生成 `equals`、`hashCode`、`toString` 与访问器方法。
- **紧凑构造器**：在赋值前校验与规范化参数。
- **浅不可变**：`record` 本身字段 `final`，但若组件是可变 `List`，外部仍可修改其内容。

## 4. 底层原理

`record` 编译后是 `final` 类，继承 `java.lang.Record`，不能继承其他类。`equals` 按组件逐个比较（数组组件按引用比较，故 record 含数组时要自己重写）。组件不可变只是要求外部不能改，编译器不会替你拷贝 `List`。

## 5. 执行流程

构造参数 → 紧凑构造器校验/拷贝 → 字段赋值 → 自动 `equals/hashCode/toString`；访问器直接返回组件。

## 6. 代码示例

[RecordDemo.java](../examples/RecordDemo.java)：紧凑构造器校验、`List.copyOf` 防御性拷贝、浅不可变反例。

```powershell
java 01-java-core/examples/RecordDemo.java
```

## 7. 实战练习

设计 `OrderItem(sku, quantity, price, tags)`：校验非空与正数；`tags` 不可被外部修改；写出"外部修改原列表后 record 内容不变"的测试。

## 8. 常见问题

- `record` 含 `List` 组件时不做 `List.copyOf`，外部改列表会破坏键契约。
- `record` 含数组时 `equals` 按引用比较，需要重写。
- `record` 不能声明实例字段的默认值以外的可变状态，需要可变状态时用普通类。

## 9. 性能与风险

`record` 没有额外运行时开销；防御性拷贝有小成本，但对小集合可忽略。不要为了少写代码把实体（有 JPA 代理）改成 record。

## 10. 面试问题

1. `record` 与普通类有什么区别？答题包含 final、继承 Record、自动方法。
2. `record` 是深度不可变吗？答题包含浅不可变、可变组件引用。
3. 什么时候不该用 `record`？答题包含需要可变状态、需要无参构造、实体类。

## 11. 验收标准

示例通过；独立练习包含防御性拷贝与校验测试；能解释浅不可变反例。

## 12. 参考资料

- [JDK 21 Record](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Record.html)
- [JLS 21 record 类](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.10)