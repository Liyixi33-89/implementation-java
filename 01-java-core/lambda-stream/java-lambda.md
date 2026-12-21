---
title: 函数式接口与 Lambda
id: java-lambda
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-oop"]
tags: ["Java", "Lambda", "Predicate"]
estimated_hours: 2
---

# 函数式接口与 Lambda

## 1. 学习目标

用 `Predicate`/`Function`/`BiFunction`/`Consumer`/`Supplier` 组合行为；能说明捕获变量的 `effectively final` 约束；知道 Lambda 副作用与可读性的边界。

## 2. 前置知识

`java-oop`：[封装、继承与多态](../oop/java-oop.md)。需要理解接口、方法引用与回调。

## 3. 核心概念

- **函数式接口**：只有一个抽象方法的接口（`@FunctionalInterface`）。
- **常用接口**：`Predicate<T>`（test）、`Function<T,R>`（apply）、`BiFunction<T,U,R>`、`Consumer<T>`（accept）、`Supplier<T>`（get）。
- **组合**：`and/or/negate`、`compose/andThen`，注意顺序。
- **捕获**：Lambda 可引用 final 或 effectively final 的局部变量。

## 4. 底层原理

Lambda 在运行时由 `invokedynamic` 生成实现函数式接口的实例（不是匿名内部类，也不生成新的 class 文件）；捕获的变量以值拷贝方式进入合成字段。因此被捕获的局部变量必须是 final/effectively final——否则拷贝值与后续修改不一致。`this` 在 Lambda 中指向外围实例（与匿名类不同）。

## 5. 执行流程

定义函数式接口变量 → 组合（andThen/compose）→ 传入 Stream 或方法参数 → 调用时执行 → 若涉及外部可变状态需确认是否线程安全。

## 6. 代码示例

[LambdaDemo.java](../examples/LambdaDemo.java)：`Predicate` 的 `and/or/negate`、`Function` 的 `compose/andThen` 顺序、`BiFunction`、`Supplier`、捕获 `effectively final`、`Consumer` 副作用、方法引用。

```powershell
java 01-java-core/examples/LambdaDemo.java
```

期望输出 `PASS LambdaDemo`。

## 7. 实战练习

定义订单记录 `Order(user, status, amount)`，用 `Predicate<Order>` 组合出：
1. 已支付且金额 ≥ 100；
2. 未支付或金额 < 50，并取反；
3. 写一个 `Function<Order, String>` 取用户，再 `andThen` 转大写；
4. 说明为什么在 Lambda 内改写外部 `int` 变量会编译失败（写进注释）。

## 8. 常见问题

- 在 Lambda 内修改外部局部变量 → 编译错误（必须 effectively final）。
- `andThen` 与 `compose` 顺序相反：`f.andThen(g)` 先 f 后 g；`f.compose(g)` 先 g 后 f。
- `Consumer` 里做副作用（写外部集合）可读性差，优先用 Stream 收集。
- 方法引用 `String::length` 与 `s -> s.length()` 等价，但重载时需注意目标类型。
- Lambda 里 `this` 指外围类，不是 Lambda 自身。

## 9. 性能与风险

Lambda 每次求值可能复用调用点缓存（非捕获 Lambda 通常复用单例）；捕获变量会分配对象，高频路径可考虑提前构造。风险主要是可读性：过长的 Lambda 链、副作用与并发修改外部集合。

## 10. 面试问题

1. 为什么 Lambda 捕获的局部变量必须 effectively final？答：按值拷贝，改值会与拷贝不一致。
2. `andThen` 和 `compose` 的区别？答：执行顺序不同。
3. Lambda 与匿名内部类在 `this` 上有什么区别？答：Lambda 的 this 是外围实例。
4. 方法引用有哪几种？答：静态、实例绑定、实例非绑定、构造器。
5. 函数式接口如何定义？答：单抽象方法 + `@FunctionalInterface`。

## 11. 验收标准

示例通过；独立练习的 Predicate 组合与 Function 顺序正确；能解释捕获约束与副作用边界。

## 12. 参考资料

- [JDK 21 Predicate](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/function/Predicate.html)
- [JDK 21 java.util.function](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/function/package-summary.html)