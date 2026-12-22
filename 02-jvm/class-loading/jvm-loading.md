---
title: 类加载与双亲委派
id: jvm-loading
category: jvm
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-reflection"]
tags: ["JVM", "ClassLoader", "Delegation"]
estimated_hours: 4
---

# 类加载与双亲委派

## 1. 学习目标

说清类加载过程（加载、验证、准备、解析、初始化）；解释双亲委派模型与破坏它的场景（SPI、热部署、容器隔离）；理解"同一个类被不同类加载器加载是不同类型"；知道何时初始化（`new`/静态方法/反射/父类先初始化）。

## 2. 前置知识

`java-reflection`：[反射与动态调用](../../01-java-core/reflection/java-reflection.md)。

## 3. 核心概念

- **类加载器层级**：Bootstrap（`null`）→ Platform → App → 自定义。
- **双亲委派**：先委托父加载器，父加载不了再自己加载；避免类被重复加载。
- **加载阶段**：加载 → 验证 → 准备（静态变量零值）→ 解析 → 初始化（执行 `<clinit>`）。
- **主动使用**：`new`、读/写静态字段（非编译期常量）、调用静态方法、反射、子类初始化、实现类的默认方法等。
- **类型身份**：`类加载器 + 类全限定名` 决定唯一性；不同加载器加载同名类不相等。
- **打破双亲委派**：SPI（线程上下文类加载器）、Tomcat 类加载隔离、OSGi 模块化。

## 4. 底层原理

`ClassLoader.loadClass` 默认实现：先查已加载 → 委托父加载器（`parent.loadClass`）→ 父找不到才 `findClass`。`defineClass` 把字节码转为 `Class` 对象。`<clinit>` 由 JVM 保证线程安全且只执行一次（首次主动使用时）。父子关系是组合而非继承。Bootstrap 用 C/C++ 实现，在 Java 中表现为 `null`。

## 5. 执行流程

`loadClass(name)` → 已加载？→ 父加载器 → Bootstrap → 找不到则当前加载器 `findClass`（读字节码）→ `defineClass` → 验证 → 准备 → 解析 → 首次主动使用时初始化。

## 6. 代码示例

[ClassLoadingDemo.java](../examples/ClassLoadingDemo.java)：类加载器层级（App/Platform/Bootstrap）、双亲委派优先父加载器、同一类被两个不同 `ClassLoader` 加载后 `classA != classB`、同加载器复用 `Class`、`URLClassLoader` 加载、`ClassNotFoundException`、线程上下文类加载器。

```powershell
java 02-jvm/examples/ClassLoadingDemo.java
```

期望 `PASS ClassLoadingDemo`。示例会在临时目录编译一个极简类并清理。

## 7. 实战练习

1. 打印 `ClassLoader.getSystemClassLoader()` 及其父加载器；
2. 用两个 `URLClassLoader` 加载同一个类，断言 `classA != classB`；
3. 同一个加载器两次加载返回同一个 `Class`；
4. 加载不存在的类，断言 `ClassNotFoundException`；
5. 写一句话解释 SPI 为什么需要线程上下文类加载器。

## 8. 常见问题

- 误以为"类名相同就是同一个类"——类加载器不同则不同。
- 热部署时旧类未卸载导致 Metaspace 泄漏（类加载器仍被引用）。
- 自定义类加载器忘记调用 `resolveClass`（有时需要）。
- SPI 场景父加载器看不到子加载器实现的类，需 TCCL。
- `Class.forName` 会初始化类，`ClassLoader.loadClass` 只加载不初始化。

## 9. 性能与风险

类加载有 IO 与验证成本；大量动态生成类（代理/CGLIB）会导致 Metaspace 增长。自定义类加载器隔离是双刃剑：隔离好但容易类冲突/内存泄漏。热部署框架需管理类加载器生命周期。

## 10. 面试问题

1. 类加载过程有哪几步？答：加载、验证、准备、解析、初始化。
2. 什么是双亲委派？答：先父后子，避免重复加载。
3. 为什么需要双亲委派？答：保证核心类库唯一与安全。
4. 如何打破双亲委派？答：SPI 用线程上下文类加载器。
5. 同名类什么时候不相等？答：不同类加载器加载。

## 11. 验收标准

示例通过；独立练习覆盖层级、委派、类型身份与异常；能解释双亲委派的意义与破坏场景。

## 12. 参考资料

- [JVM 规范：类文件格式与加载](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-5.html)
- [JDK 21 ClassLoader](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ClassLoader.html)