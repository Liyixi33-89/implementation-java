---
title: Optional 的适用边界
id: java-optional
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-lambda"]
tags: ["Java", "Optional"]
estimated_hours: 1
---

# Optional 的适用边界

## 1. 学习目标

把 `Optional` 用作"可能缺失的返回值"；区分 `orElse` 与 `orElseGet` 的求值时机；知道不适合用作字段、参数和集合元素。

## 2. 前置知识

`java-lambda`：[函数式接口与 Lambda](java-lambda.md)。

## 3. 核心概念

- `Optional.of` 拒绝 null；`Optional.ofNullable` 接受 null。
- `orElse(value)` **总是**求值；`orElseGet(supplier)` 只为空时求值。
- `map/filter/flatMap` 链式处理缺失。
- `orElseThrow` 显式失败。
- 约定：`Optional` 只用于返回值，不用作字段、方法参数或集合元素。

## 4. 底层原理

`Optional` 是一个持有 `value` 的 final 类（`Optional.empty()` 为共享单例）。`orElse` 是普通参数，调用前已求值；`orElseGet` 接受 `Supplier`，只有为空时才调用 `get()`。`map` 对空返回 `Optional.empty()`，不会调用映射函数。

## 5. 执行流程

查询方法返回 `Optional` → 调用方 `map/filter/orElseGet/orElseThrow` → 缺失时走默认或异常分支；避免先 `isPresent()` 再 `get()`，直接用链式操作。

## 6. 代码示例

[OptionalDemo.java](../examples/OptionalDemo.java)：`orElse` 总是求值 vs `orElseGet` 惰性求值（用 `AtomicInteger` 计数）、`map/filter`、`orElseThrow`、`ofNullable` vs `of(null)`。

```powershell
java 01-java-core/examples/OptionalDemo.java
```

期望输出 `PASS OptionalDemo`。

## 7. 实战练习

实现 `Optional<User> findUser(long id)`：
1. 命中/未命中分支；
2. `orElse` 与 `orElseGet` 的调用次数差异（用计数器断言）；
3. `map` 取用户名并大写，空时回退；
4. `orElseThrow` 抛自定义异常；
5. 写一句注释说明为什么 `Optional` 不作为实体字段。

## 8. 常见问题

- `orElse(expensiveCall())` 即使有值也会执行 `expensiveCall()`。
- 用 `isPresent()/get()` 退化为 null 判断，失去链式优势。
- `Optional` 作为方法参数会强迫调用方包装，语义不清。
- `Optional.of(null)` 抛 NPE；不确定时用 `ofNullable`。
- `Optional` 不能序列化，不适合作为 DTO 字段。

## 9. 性能与风险

`Optional` 是小对象，通常可被 JIT 标量替换；不要在高频字段上滥用。`Optional` 在 Stream 中出现（`Optional.of` 嵌套）会降低可读性。`Optional` 不解决并发或超时问题，它只是"可能为空"的显式表达。

## 10. 面试问题

1. `orElse` 与 `orElseGet` 的区别？答：前者总是求值，后者惰性。
2. `Optional` 为什么不适合做字段或参数？答：序列化、强迫调用方包装、语义约定。
3. `map` 与 `flatMap` 的区别？答：`map` 返回 `Optional<T>` 再包一层；`flatMap` 用返回 `Optional` 的函数避免嵌套。
4. `of` 与 `ofNullable` 的区别？答：null 处理。
5. 什么时候不用 Optional？答：集合元素、字段、参数、热路径。

## 11. 验收标准

示例通过；独立练习覆盖命中/未命中与求值次数；能说明 Optional 的适用边界。

## 12. 参考资料

- [JDK 21 Optional](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Optional.html)