---
title: GC Roots、G1 与回收流程
id: jvm-gc
category: jvm
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["jvm-memory"]
tags: ["JVM", "GC", "G1"]
estimated_hours: 4
---

# GC Roots、G1 与回收流程

## 1. 学习目标

说清 GC Roots 有哪些、可达性分析如何判定垃圾（循环引用不算可达）；能解释分代、Minor/Full GC 与对象晋升；知道 G1 的 Region 与停顿目标；能把"内存泄漏"与"内存溢出"区分开。

## 2. 前置知识

`jvm-memory`：[运行时数据区](../runtime-data-area/jvm-memory.md)。

## 3. 核心概念

- **GC Roots**：线程栈局部变量、静态字段、JNI 引用、已加载类的常量引用等。
- **可达性分析**：从 Roots 出发标记；不可达即垃圾（引用计数无法处理循环引用）。
- **分代**：新生代（Eden + Survivor）、老年代；对象年龄达到阈值晋升。
- **GC 类型**：这些是**术语而非规范**，不同收集器含义不同——通常 Minor GC 指年轻代收集，Major GC 常被用来指老年代收集（有时也被混用为 Full），Full GC 指整堆 + 元空间等的全局收集。实际含义要看收集器（如 CMS 的 concurrent mode failure、G1 的 mixed GC）与其日志/GC cause，不要死记固定范围。
- **G1**：把堆划分为 Region，按停顿目标选择回收收益最高的 Region。
- **内存泄漏 vs 溢出**：泄漏是对象被不该有的引用持有；溢出是回收不掉导致空间耗尽。

## 4. 底层原理

JVM 用可达性分析判定存活。Minor GC 采用复制算法：存活对象从 Eden/Survivor 复制到另一个 Survivor，年龄 +1，超过阈值晋升老年代。G1 用 Region 记录回收成本（GC 效率），通过 `MaxGCPauseMillis` 预测选择要回收的 Region。Full GC 触发条件包括老年代不足、元空间不足、`System.gc()` 等，停顿时间最长。

## 5. 执行流程

分配对象到 Eden → Eden 满触发 Minor GC → 存活对象复制到 Survivor（年龄+1）→ 达到阈值晋升老年代 → 老年代满触发 Major/Full GC → 仍不可回收则 OOM。

## 6. 代码示例

[GcDemo.java](../examples/GcDemo.java)：从 Roots 做可达性标记、断链变垃圾、循环引用不可达（需有根才可达）、多根并集、年龄达到阈值晋升、Minor GC 保留存活对象并加年龄。

```powershell
java 02-jvm/examples/GcDemo.java
```

期望 `PASS GcDemo`。示例是规则模拟，不触发真实 GC。

## 7. 实战练习

1. 实现 `reachable(roots)`：从 Roots 标记所有可达对象；
2. 断开引用后断言对象不再可达；
3. 构造两个对象互相引用但没有根，断言仍不可达；
4. 模拟年龄晋升：阈值 15，循环 15 次后晋升；
5. 说明 `-XX:+HeapDumpOnOutOfMemoryError` 的作用。

## 8. 常见问题

- 引用计数法无法处理循环引用 → JVM 用可达性分析。
- 以为 `System.gc()` 一定会回收——只是建议，且可能触发 Full GC。
- 把"内存泄漏"与"OOM"混为一谈。
- 大量短命对象导致频繁 Minor GC（分配速率过高）。
- 大对象直接进入老年代（依收集器与区域大小）。

## 9. 性能与风险

GC 停顿影响 P99；G1 通过 `-XX:MaxGCPauseMillis` 设停顿目标——这是**软目标**，设得过小会让 G1 只选少量 Region（单次回收不充分、产生更多 Mixed/Full GC 或回收速度跟不上分配速度），结果反而是总停顿增加、吞吐下降，而不是简单的「回收不充分」。内存泄漏常见于静态集合只增不减、ThreadLocal 未 remove、监听器未注销、连接未关闭。排查工具：`jstat -gcutil`、`jmap -histo`、heap dump + MAT。

## 10. 面试问题

1. GC Roots 有哪些？答：栈局部变量、静态字段、JNI、常量引用。
2. 为什么不用引用计数？答：循环引用无法回收。
3. Minor GC 与 Full GC 的区别？答：范围与停顿。
4. G1 的特点？答：Region 化、可设停顿目标、混合回收。
5. 如何排查内存泄漏？答：dump、对比 histo、找引用链。

## 11. 验收标准

示例通过；独立练习覆盖可达性、循环引用、晋升阈值；能解释泄漏与溢出区别。

## 12. 参考资料

- [JVM 规范：自动内存管理](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-2.html#jvms-2.5.3)
- [Oracle G1 GC 调优指南](https://docs.oracle.com/en/java/javase/21/gctuning/garbage-first-g1-garbage-collector1.html)