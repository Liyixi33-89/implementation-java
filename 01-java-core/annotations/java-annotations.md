---
title: 注解与运行时解析
id: java-annotations
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-reflection"]
tags: ["Java", "Annotation", "Inherited"]
estimated_hours: 2
---

# 注解与运行时解析

## 1. 学习目标

自定义注解并声明 `@Retention`/`@Target`；在运行时扫描注解；说明 `Retention`、`Target`、`Inherited` 的边界（尤其字段注解不会继承）。知道注解只是标记，不是语言层强制。

## 2. 前置知识

`java-reflection`：[反射与动态调用](../reflection/java-reflection.md)。需要会用反射读取类/字段/方法。

## 3. 核心概念

- **元注解**：`@Retention`（`SOURCE/CLASS/RUNTIME`）、`@Target`（可标注位置）、`@Inherited`（仅对类继承有效）、`@Documented`、`@Repeatable`。
- **运行时可见**：只有 `RetentionPolicy.RUNTIME` 才能通过反射读到。
- **`getAnnotation` vs `getDeclaredAnnotations`**：前者含继承（对类），后者只本类声明。
- **标记注解不阻止修改**：`@ReadOnly` 只是标记，反射仍可通过 `setAccessible` 改写字段。

## 4. 底层原理

注解编译后作为 `RuntimeVisibleAnnotations` 等属性写入 class 文件；加载时由 JVM 解析成 `Annotation` 代理对象。`@Retention(CLASS)` 保留在 class 文件但运行时不可见；`SOURCE` 只用于编译期（如 `@Override`、Lombok）。`@Inherited` 仅影响类注解的继承查询，不影响字段/方法。**字段注解不会被继承**：子类 `getDeclaredFields()` 不含父类字段。

## 5. 执行流程

定义注解（@Retention RUNTIME + @Target）→ 在类/字段上使用 → 运行时 `Class.getDeclaredFields()` 遍历 → `field.isAnnotationPresent` / `getAnnotation` 读取属性 → 按注解做校验/注册/映射。

## 6. 代码示例

[AnnotationDemo.java](../examples/AnnotationDemo.java)：自定义 `@ReadOnly`（FIELD）与 `@Auditable`（TYPE + `@Inherited`）扫描、`Retention`/`Target` 读取、字段注解不继承、类注解可继承、反射改写标记字段的反例。

```powershell
java 01-java-core/examples/AnnotationDemo.java
```

期望 `PASS AnnotationDemo`。

## 7. 实战练习

实现"只读字段扫描"：
1. 自定义 `@ReadOnly`（RUNTIME、FIELD），分别标注在基类与子类字段上；
2. 写 `readOnlyFields(Class<?>)` 返回该类声明的只读字段名；
3. 断言子类不会扫描到父类字段（字段注解不继承）；
4. 自定义 `@Auditable`（TYPE + `@Inherited`），断言子类能读到父类注解；
5. 写一段注释说明 `Retention` 三种取值对反射可见性的影响。

## 8. 常见问题

- 忘记 `@Retention(RUNTIME)` → 运行时读不到注解（常见错误）。
- 以为"加了 `@ReadOnly` 就改不了字段"——注解不是语言强制。
- `@Inherited` 只对类注解有效，字段/方法不继承。
- `getAnnotations()` 对字段只返回本字段声明的。
- 注解属性默认值必须是编译期常量。

## 9. 性能与风险

注解扫描在启动时做一次可接受，不要在热路径反复 `getDeclaredFields`（可缓存结果）。`@Retention(SOURCE)` 可用于代码生成（Lombok 类），不产生运行时开销。风险：注解不校验时可能被误用；用注解做 AOP/校验时必须明确哪些位置有效（Target）与是否运行时可见。

## 10. 面试问题

1. `@Retention` 三种取值的区别？答：SOURCE 编译期、CLASS class 文件、RUNTIME 运行时可见。
2. `@Target` 的作用？答：限定注解可标注的声明位置。
3. `@Inherited` 的边界？答：只对类继承生效，字段/方法不继承。
4. 注解能强制业务约束吗？答：不能，需配合运行时处理逻辑或编译期处理器。
5. 如何实现注解驱动的校验？答：RUNTIME 注解 + 反射扫描 + 校验器。

## 11. 验收标准

示例通过；独立练习覆盖扫描、继承边界与 Retention 说明；能解释注解不强制约束。

## 12. 参考资料

- [JDK 21 java.lang.annotation](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/annotation/package-summary.html)
- [JLS 21 注解](https://docs.oracle.com/javase/specs/jls/se21/html/jls-9.html#jls-9.6)