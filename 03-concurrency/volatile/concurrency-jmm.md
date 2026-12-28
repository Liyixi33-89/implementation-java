---
title: JMM、happens-before 与 volatile
id: concurrency-jmm
category: concurrency
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["concurrency-threads"]
tags: ["JMM", "volatile", "happens-before"]
estimated_hours: 4
---

# JMM、happens-before 与 volatile

## 1. 学习目标

说清 Java 内存模型的三个特性（可见性、有序性、原子性）；用 happens-before 规则解释 volatile、start/join、锁、CountDownLatch 的可见性；知道 volatile 不保证复合操作原子性。

## 2. 前置知识

`concurrency-threads`：[线程生命周期与基础同步](../thread-basics/concurrency-threads.md)。需要理解线程与共享变量。

## 3. 核心概念

- **可见性**：一个线程的写对另一个线程何时可见。
- **有序性**：编译器/CPU 可能重排序，JMM 用 happens-before 约束。
- **原子性**：volatile 读写的单次操作原子，但 `i++` 这种"读-改-写"复合操作不原子。
- **happens-before 规则**：程序顺序、监视器锁、volatile 写读、线程 start/join、传递性。
- **final 字段**：只有「构造完成且对象引用在构造结束前没有从 `this` 逸出」时，才能保证其他线程看到的 final 字段是正确初始化的（JLS 17.5 的 final 字段语义）。若构造器把 `this` 泄漏给别的线程（发布到静态字段、注册监听器、启动线程），别的线程可能看到 final 字段的默认值。

## 4. 底层原理

JMM 规定线程间允许观察到哪些写入，不要求每次读写都访问物理内存。对同一个 `volatile` 变量，写 happens-before 后续的读；与两线程各自的程序顺序组合，可发布之前的普通字段写入。JVM 如何实现这些顺序约束依赖架构与优化，不等于每次固定插入同一条机器屏障。释放监视器 happens-before 后续获取同一监视器。`Thread.start()` 前的动作对子线程可见；成功等待该线程终止后可以看到其动作，但限时 `join` 返回本身不保证线程已终止。普通字段也可通过这些同步关系安全传递。

## 5. 执行流程

线程 A 写共享变量 → volatile 写/释放锁/countDown → 线程 B 通过 volatile 读/获取锁/await 建立 happens-before → 线程 B 读到最新值。没有这种关系时，线程 B 可能一直读到旧值（尤其 JIT 优化后）。

## 6. 代码示例

[JmmDemo.java](../examples/JmmDemo.java)：`volatile` 标志位与数据可见、`start/join`、`CountDownLatch` 的 happens-before、`final` 字段安全发布。

```powershell
java 03-concurrency/examples/JmmDemo.java
```

期望 `PASS JmmDemo`。

## 7. 实战练习

1. 写一个 `volatile boolean ready` + 普通变量 `payload`，写线程先写 payload 再置 ready，读线程自旋等待 ready 后读 payload；
2. 用 `Thread.start()/join()` 验证可见性；
3. 用 `CountDownLatch` 验证可见性；
4. 写 `final` 字段对象并由其他线程读取；
5. 说明为什么 `volatile int count; count++` 仍会丢更新（复合操作不原子）。

## 8. 常见问题

- 以为 `volatile` 保证原子性 → `++` 仍非原子。
- 双重检查单例不加 `volatile` 可能拿到半初始化对象。
- 用 `sleep` 等线程结束而不是 `join`（不可靠）。
- 用普通 boolean 做停止标志 → JIT 可能优化成死循环。
- 以为锁只在进入时同步 —— 释放锁 happens-before 后续获取。

## 9. 性能与风险

volatile 读几乎无额外成本，写有屏障开销；高频 `volatile` 写可能成为瓶颈。自旋等待要设超时与 `Thread.onSpinWait()`；不要用 `Thread.stop`。无同步的共享可变状态是最高风险：数据竞争难以复现，必须用锁/原子类/消息传递。

## 10. 面试问题

1. JMM 的三个特性？答：可见性、有序性、原子性。
2. volatile 的作用？答：可见性 + 禁止重排序，不保证复合原子。
3. 什么是 happens-before？列出几条规则。答：程序顺序、锁、volatile、start/join、传递性。
4. DCL 为什么需要 volatile？答：防止看到未初始化完成的对象。
5. final 的安全发布？答：构造完成且 `this` 未在构造期逸出时，final 字段对其他线程可见；若 `this` 逸出，可能看到默认值。

## 11. 验收标准

示例通过；独立练习覆盖四种 happens-before；能解释 volatile 的边界。

## 12. 参考资料

- [JLS 21 第 17 章 线程与锁](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html)
- [JLS 21 volatile](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.3.1.4)