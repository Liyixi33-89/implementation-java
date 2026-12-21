---
title: 泛型擦除与 PECS
id: java-generics
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-oop"]
tags: ["Java", "Generics", "PECS"]
estimated_hours: 3
---

# 泛型擦除与 PECS

## 1. 学习目标

能写出类型安全的通用方法（`copy`/`sum`/`firstOr`），正确选择 `extends` 与 `super`，说明擦除带来的限制，并知道何时用 `Class<T>` 工厂绕过 `new T()` 的限制。

## 2. 前置知识

`java-oop`：[封装、继承与多态](../oop/java-oop.md)。需要理解接口与实现、多态分派、`Comparable` 用法。

## 3. 核心概念

- **泛型擦除**：编译后类型参数被擦除为边界（无界擦除为 `Object`），运行时看不到 `T`。
- **PECS**：Producer Extends, Consumer Super —— 只读数据源用 `? extends T`，只写目标用 `? super T`。
- **上界**：`<N extends Number>` 限定类型参数必须是 `Number` 的子类型，并允许调用 `Number` 的方法。
- **桥接方法**：编译器为保持覆写多态性生成的合成方法，可用 `javap -v` 看到。
- **`Class<T>` 工厂**：擦除后无法 `new T()`/`new T[]`，需由调用方传入类型令牌。

## 4. 底层原理

擦除发生在编译期：`List<String>` 与 `List<Integer>` 运行时都是 `List`。这带来三条限制：不能 `new T()`、不能 `new T[]`、不能对参数化类型做 `instanceof`（只能 `instanceof List<?>`）。同时编译器插入强制转换与桥接方法。上界擦除到边界类型，所以 `<N extends Number>` 方法内可调用 `doubleValue()`。

## 5. 执行流程

调用方传入具体类型的容器 → 编译器按签名检查类型 → 擦除为原始类型并插入 cast → 运行时只校验原始类型 → 若方法需要构造 `T`，改为调用方传 `Class<T>` 或 `Supplier<T>` 工厂。

## 6. 代码示例

[GenericsDemo.java](../examples/GenericsDemo.java)：`copy` 的 PECS、上界求和、擦除后运行时类型相同、只读 `instanceof` 通配符。

```powershell
java 01-java-core/examples/GenericsDemo.java
```

期望输出 `PASS GenericsDemo`。示例已登记在 `scripts/examples.json` 并通过统一检查；通过只说明代码行为，不代表个人已掌握。

## 7. 实战练习

写一个类型安全 `copy(List<? super T> dst, List<? extends T> src)`，并扩展：
1. 用 `List<Number>` 接收 `List<Integer>` 的内容；
2. 写 `firstOr(List<T>, T)` 处理空列表；
3. 写一个 `create(Class<T> type)` 演示为什么不能 `new T()`；
4. 用 `javap -v` 查看桥接方法（写一句你看到的输出）。

## 8. 常见问题

- 不能写 `if (list instanceof List<String>)`，只能 `instanceof List<?>`。
- 泛型数组创建受限：`new List<String>[10]` 非法；用 `List<List<String>>` 或反射/工厂。
- `List<? extends T>` 不能 `add`（除 null），但可以 `get` 读出 `T`。
- 静态方法不能直接使用类的类型参数，需在方法上重新声明 `<T>`。
- 擦除会让重载冲突：`m(List<String>)` 与 `m(List<Integer>)` 同签名。

## 9. 性能与风险

泛型不引入运行时代价（只有编译期检查和 cast）。风险集中在 API 设计：过度嵌套的通配符（`? super ? extends T`）可读性差；`Class<T>` 工厂配合反射有反射开销并需要异常处理；不要用原始类型（raw type）绕过类型安全。

## 10. 面试问题

1. 什么是类型擦除？会带来哪些限制？答：编译期擦除到边界，不能 new T、不能参数化 instanceof、不能泛型数组。
2. `? extends T` 与 `? super T` 怎么选？答：PECS，生产者只读用 extends，消费者只写用 super。
3. 为什么 `List<? extends Number>` 不能 add Integer？答：编译器无法保证实际类型可能是 Double 等。
4. 桥接方法是什么？答：为保持多态覆写，编译器生成的合成方法，可用 `javap` 看到。
5. 为什么不能 `new T()`？如何解决？答：擦除后无构造信息，传 `Class<T>` 或 `Supplier<T>`。

## 11. 验收标准

示例通过；独立完成 copy + firstOr + create(Class) 并覆盖空输入/混合类型；能讲清 PECS 与三条擦除限制。

## 12. 参考资料

- [JLS 21 泛型章节](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html#jls-4.5)
- [JDK 21 Class](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Class.html)