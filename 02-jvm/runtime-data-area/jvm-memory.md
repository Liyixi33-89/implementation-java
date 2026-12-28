---
title: 运行时数据区
id: jvm-memory
category: jvm
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-oop"]
tags: ["JVM", "内存模型", "栈帧"]
estimated_hours: 4
---

# 运行时数据区

## 1. 学习目标

说清 JVM 运行时数据区的划分与线程归属；能解释栈帧、堆、方法区/元空间各存什么；能区分 `StackOverflowError` 与堆 OOM 的成因；知道直接内存与堆的区别。

## 2. 前置知识

`java-oop`：[封装、继承与多态](../../01-java-core/oop/java-oop.md)。

## 3. 核心概念

- **线程私有**：程序计数器、虚拟机栈（栈帧）、本地方法栈。
- **线程共享**：堆（对象与数组）、方法区（JVM 规范定义的逻辑运行时区域：类元数据、运行时常量池）。
- **方法区 vs 元空间**：方法区是**规范概念**；元空间（Metaspace）是 **HotSpot 的实现**，JDK 8+ 用本地内存存放类元数据。不要直接把「静态变量」说成元空间的内容。
- **静态变量在 HotSpot 的落点**：静态字段与 `Class` 镜像对象关联（`Class` 对象本身在堆），静态引用的对象也在堆；JDK 8+ 元空间主要存类的元数据（方法字节码、常量池、注解等），不是「所有静态变量」。
- **直接内存**：NIO `ByteBuffer.allocateDirect`，不在堆内，受 `MaxDirectMemorySize` 限制。
- **栈帧**：局部变量表、操作数栈、动态链接、方法返回地址。
- **StackOverflowError**：栈深度超限；**OutOfMemoryError: Java heap space**：堆不足。

## 4. 底层原理

每个线程创建时分配独立的虚拟机栈；方法调用压入栈帧，返回弹出。局部变量（基本类型值、对象引用）存在栈帧里，对象本体在堆。类首次加载时元数据写入方法区（JDK 8+ 为元空间，使用本地内存）。对象创建经过类加载检查、分配内存（TLAB）、初始化零值、设置对象头、执行构造方法。

## 5. 执行流程

线程启动 → 分配栈 → 方法调用压栈 → 局部变量入栈帧 → 创建对象（堆分配）→ 引用指向堆对象 → 方法返回弹栈 → 对象不再可达后由 GC 回收。

## 6. 代码示例

[JvmMemoryDemo.java](../examples/JvmMemoryDemo.java)：线程栈独立（各自递归到 2000 层）、受控捕获 `StackOverflowError`、堆对象跨线程可见、`Class` 对象唯一（元数据）、直接内存 `ByteBuffer`。

```powershell
java 02-jvm/examples/JvmMemoryDemo.java
```

期望 `PASS JvmMemoryDemo`。示例不制造真实 OOM（见 `jvm-oom`）。

## 7. 实战练习

1. 写两个线程各自递归到相同深度，验证互不影响；
2. 在独立线程触发 `StackOverflowError` 并捕获，说明为什么不会影响主线程；
3. 创建堆对象由另一线程修改，验证可见性；
4. 说明 `Class` 对象存在哪里（元数据）；
5. 用 `ByteBuffer.allocateDirect` 分配并说明它不受 `-Xmx` 限制。

## 8. 常见问题

- 把局部变量理解成在堆里——基本类型值和引用在栈帧，对象本体在堆。
- 以为 `-Xmx` 限制所有内存——直接内存、元空间、线程栈另有上限。
- 递归过深 → `StackOverflowError`，不是 OOM。
- 「静态变量都在元空间」是教材式简化：规范里方法区只规定逻辑归属；HotSpot 中静态字段与堆里的 `Class` 镜像关联，静态引用的对象在堆，元空间存的是类元数据（`jmap -stats`/`jcmd VM.metaspace` 可验证）。
- JDK 8 之后没有"永久代"，HotSpot 改用元空间（本地内存），仍受 `MaxMetaspaceSize` 约束。

## 9. 性能与风险

栈大小 `-Xss` 影响可创建线程数与递归深度；堆过大导致 GC 停顿增加；元空间泄漏常见于动态生成类（代理、反射、Groovy）。直接内存泄漏表现为堆外内存上涨、堆 dump 看不出。

## 10. 面试问题

1. JVM 运行时数据区有哪些？哪些线程私有？答：PC、栈、本地方法栈私有；堆、元空间共享。
2. 栈帧包含什么？答：局部变量表、操作数栈、动态链接、返回地址。
3. `StackOverflowError` 与 OOM 的区别？答：栈深度 vs 堆空间。
4. 元空间与永久代的区别？答：JDK 8 起用本地内存，无固定大小上限（可设 MaxMetaspaceSize）。
5. 直接内存是什么？答：堆外，NIO 使用。

## 11. 验收标准

示例通过；独立练习覆盖栈隔离、SOE、堆共享、元数据与直接内存；能画出数据区图并说明线程归属。

## 12. 参考资料

- [JVM 规范：运行时数据区](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-2.html#jvms-2.5)
- [JDK 21 java.lang.Runtime](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Runtime.html)