---
title: GC 日志与调优
id: jvm-tuning
category: jvm
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["jvm-gc"]
tags: ["JVM", "GC Log", "Tuning"]
estimated_hours: 4
---

# GC 日志与调优

## 1. 学习目标

会读 GC 日志（停顿时间、频率、老年代变化）；能根据日志判断"正常/停顿过长/GC 频繁/疑似内存泄漏"；知道常用 JVM 参数（`-Xms/-Xmx/-XX:MaxGCPauseMillis`）与容器环境下的 `MaxRAMPercentage`；坚持"先测量再调优"。

## 2. 前置知识

`jvm-gc`：[GC Roots、G1 与回收流程](../garbage-collection/jvm-gc.md)。

## 3. 核心概念

- **GC 日志**：`-Xlog:gc*`（JDK 9+ 统一日志）；记录每次 GC 的时间、停顿、各代变化。
- **调优指标**：停顿时间（max/avg pause）、GC 频率、老年代增长趋势。
- **常见参数**：`-Xms -Xmx`（设相同避免动态扩容）、`-XX:MaxGCPauseMillis`（G1 目标）、`-XX:+HeapDumpOnOutOfMemoryError`、`-Xlog:gc*`。
- **容器**：`-XX:MaxRAMPercentage=75` 按容器内存比例设堆；`-XX:+UseContainerSupport` 默认开启。
- **诊断结论**：老年代只增不减 → 疑似泄漏；Full GC 停顿时长 → 检查堆/收集器；Young GC 频率过高 → 检查分配速率/新生代。

## 4. 底层原理

GC 日志由 JVM 在每次回收事件时输出。停顿时间来自 STW（Stop-The-World）暂停；G1 通过 Region 与停顿预测控制单次停顿。老年代持续增长说明对象晋升后无法回收——可能是缓存无上限、静态集合、ThreadLocal 或大对象。调参能缓解现象但无法修复泄漏根因。

## 5. 执行流程

开启 GC 日志 → 运行压测/采集 → 汇总停顿/频率/老年代趋势 → 判断类型 → 调整参数（或改代码）→ 复测对比。

## 6. 代码示例

[JvmTuningDemo.java](../examples/JvmTuningDemo.java)：GC 事件分析（平均/最大停顿、每分钟频率、老年代增长判定）、健康/长停顿/频繁/疑似泄漏四类诊断、新生代+老年代容量估算、空日志拒绝。

```powershell
java 02-jvm/examples/JvmTuningDemo.java
```

期望 `PASS JvmTuningDemo`。示例是日志分析规则的模拟，非真实 GC 日志。

## 7. 实战练习

1. 构造 10 次 Young GC（老年代不变）→ 诊断"GC 正常"；
2. 加一次 1500ms Full GC → 诊断"停顿过长"；
3. 构造每分钟 60 次 Young GC → 诊断"频繁"；
4. 构造老年代每次增长 30 → 诊断"疑似内存泄漏"；
5. 计算新生代 512MB + survivorRatio=8 + 老年代 2048MB 的总堆。

## 8. 常见问题

- 直接照抄 `-Xmn` 固定新生代导致调优僵化。
- 不设 `-Xms=-Xmx` 导致堆动态扩缩容抖动。
- 只调参数不查泄漏（老年代持续增长调参无效）。
- 容器里用 `-Xmx4g` 超出容器限制被 OOMKill。
- 看 GC 日志只看次数不看停顿与老年代趋势。

## 9. 性能与风险

调大堆减少 GC 频率但可能增加单次停顿、影响内存占用；G1 `MaxGCPauseMillis` 设太小会回收不充分。生产开启 GC 日志文件滚动避免磁盘写满。`HeapDumpOnOutOfMemoryError` 会写大文件，需确认磁盘空间与权限。

## 10. 面试问题

1. 常用 JVM 调优参数？答：Xms/Xmx、MaxGCPauseMillis、Xlog:gc*。
2. 如何判断内存泄漏？答：老年代持续增长不回收。
3. GC 日志看什么？答：停顿、频率、各代变化。
4. 容器里的堆参数？答：MaxRAMPercentage。
5. 调参能解决泄漏吗？答：不能，只缓解。

## 11. 验收标准

示例通过；独立练习能对四类日志给出诊断；能说出参数作用与容器注意事项。

## 12. 参考资料

- [JDK 21 垃圾收集调优指南](https://docs.oracle.com/en/java/javase/21/gctuning/)
- [JDK 21 统一日志](https://docs.oracle.com/en/java/javase/21/troubleshoot/unified-logging.html)