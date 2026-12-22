---
title: OOM 与引用链排查
id: jvm-oom
category: jvm
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["jvm-tuning"]
tags: ["JVM", "OOM", "HeapDump", "MAT"]
estimated_hours: 4
---

# OOM 与引用链排查

## 1. 学习目标

区分 `Java heap space`、`Metaspace`、`Direct buffer memory`、`unable to create native thread`、`GC overhead limit exceeded`；会从 heap dump 找保留集最大的对象与引用链；能写出"现象 → 复现 → 根因 → 修复 → 回归"的排查记录。

## 2. 前置知识

`jvm-tuning`：[GC 日志与调优](../jvm-tuning/jvm-tuning.md)。

## 3. 核心概念

- **OOM 类型**：堆（对象太多/泄漏）、元空间（类加载/动态代理）、直接内存（NIO 堆外）、线程数（native thread）、GC overhead（回收太少导致 CPU 全在 GC）。
- **Heap Dump**：`jmap -dump` 或 `-XX:+HeapDumpOnOutOfMemoryError` 生成；MAT 打开。
- **Dominator Tree / Retained Size**：支配树看谁持有最多内存；保留集表示"移除该对象能释放多少"。
- **引用链**：从 GC Root 到泄漏对象的路径（根：静态字段、Thread、JNI）。
- **常见泄漏源**：静态集合只增不减、ThreadLocal 未 remove、缓存无上限、监听器未注销、连接/流未关闭、大对象缓存。
- **排查六步**：看 OOM 全文与 GC 日志 → 获取 dump → 直方图 → 支配树/保留集 → 引用链定位代码 → 修复并回归。

## 4. 底层原理

OOM 是分配失败或回收后仍不足。堆 OOM：对象不可达但被根引用（泄漏）或分配速率过高。元空间 OOM：动态生成类（代理、反射、脚本）或类加载器泄漏（热部署未卸载）。直接内存 OOM：`ByteBuffer.allocateDirect` 未释放或超 `MaxDirectMemorySize`。线程 OOM：线程数超过系统限制（每线程有栈）。GC overhead：GC 占用 98% 以上时间但回收极少。

## 5. 执行流程

收到 OOM 告警 → 记录完整错误与时间 → 取 heap dump（若未开则先开参数）→ MAT 看直方图/支配树 → 找保留集最大的对象与引用链 → 映射到代码 → 修复（限容/移除引用/关闭资源）→ 回归验证内存与 GC 曲线。

## 6. 代码示例

[JvmOomDemo.java](../examples/JvmOomDemo.java)：五种 OOM 消息分类、静态集合泄漏候选与保留比例、引用链从静态根查找、ThreadLocal 引用链（Thread → ThreadLocalMap → value）、移除根引用后无候选、排查六步清单。

```powershell
java 02-jvm/examples/JvmOomDemo.java
```

期望 `PASS JvmOomDemo`。示例不制造真实 OOM（规则模拟），真实演练需隔离环境并设置 `-Xmx`。

## 7. 实战练习

1. 对五种 OOM 消息写出分类；
2. 构造静态集合泄漏场景，找出保留比例 100% 的候选并打印引用链；
3. 移除静态引用后断言无泄漏候选；
4. 构造 ThreadLocal 未 remove 的引用链，断言能找到 Thread/ThreadLocalMap/value；
5. 写出六步排查清单，并说明每步用到的工具。

## 8. 常见问题

- 只看"OutOfMemoryError"不看全文类型，误判方向。
- 没有 heap dump 只能猜（提前开参数）。
- MAT 只看看直方图不看支配树，找错根因对象。
- 修复了现象（调大堆）没修根因（集合无上限）。
- ThreadLocal 用在线程池线程上忘记 remove。

## 9. 性能与风险

Heap dump 文件很大（与堆大小相当），需确认磁盘与权限；生产 dump 可能停顿，尽量用 `jmap -dump` 或 OOM 自动 dump。分析时不要在生产机上做。修复后要压测回归，不能只靠"看起来好了"。

## 10. 面试问题

1. OOM 有哪几种？答：堆、元空间、直接内存、线程数、GC overhead。
2. 如何排查内存泄漏？答：dump + MAT 支配树/引用链。
3. 内存泄漏与溢出的区别？答：泄漏是对象不该被持有；溢出是分配失败。
4. 常见泄漏原因？答：静态集合、ThreadLocal、缓存无界、连接未关。
5. ThreadLocal 为什么会泄漏？答：线程存活且 value 未被清理（key 弱引用但 value 强引用）。

## 11. 验收标准

示例通过；独立练习能定位引用链与根因；能在隔离环境制造 OOM 并用 MAT 分析写出复盘（需真实演练记录）。

## 12. 参考资料

- [JDK 21 故障排查指南](https://docs.oracle.com/en/java/javase/21/troubleshoot/)
- [Eclipse Memory Analyzer](https://eclipse.dev/mat/)