---
title: TraceId、指标与压测证据
id: eng-observe
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-debug", "concurrency-thread-pool"]
tags: ["Observability", "TraceId", "Metrics", "P95"]
estimated_hours: 4
---

# TraceId、指标与压测证据

## 1. 学习目标

用 TraceId 把一个请求的 span 与日志串起来；计算 P50/P95/P99 与错误率并基于阈值告警；知道压测报告必须包含环境/数据/并发/时长/指标；能把"指标异常"定位到具体 span。

## 2. 前置知识

`eng-debug`：[调试与问题复盘](../code-review/eng-debug.md)；`concurrency-thread-pool`：[线程池执行流程与拒绝策略](../../03-concurrency/thread-pool/concurrency-thread-pool.md)。

## 3. 核心概念

- **TraceId**：一次请求的全局标识，贯穿服务/MQ/日志。
- **Span**：一次操作（HTTP、DB、MQ）；有 `spanId`、`parentSpanId`、起止时间。
- **指标**：计数（QPS）、错误率、延迟分位（P50/P95/P99）。
- **分位计算**：排序后取第 p 百分位；平均值会掩盖长尾。
- **告警**：阈值（错误率 > 5%、P99 > 500ms）；需避免噪声与漏报。
- **压测报告**：环境、数据量、并发模型、持续时间、预热、指标、瓶颈定位依据。
- **可观测三支柱**：日志、指标、链路；对应不同问题。

## 4. 底层原理

TraceId 通常由入口生成并写入 MDC（日志上下文），跨线程/跨服务传递（HTTP header、MQ 消息头）。Span 树按 parent 关系还原调用链，最慢 span 即瓶颈（或包含自耗时）。分位比平均更能反映长尾：P99 表示 99% 请求的耗时不超过该值。告警基于滑动窗口统计，阈值过低噪声大、过高漏报。

## 5. 执行流程

请求进入 → 生成 TraceId → 创建 root span → 子调用创建 child span → 记录日志带 TraceId → 结束 span → 上报。指标：每次请求计数/耗时/是否错误 → 聚合 → 告警规则评估。

## 6. 代码示例

[ObservabilityDemo.java](../examples/ObservabilityDemo.java)：TraceId 贯穿 3 个 span（父子关系）、按 TraceId 过滤日志、错误率 8%、P50/P95 分位（90 个 10ms + 10 个 900ms）、两条告警触发、健康系统不告警、空指标不除零、最慢 span 定位。

```powershell
java 08-engineering/examples/ObservabilityDemo.java
```

期望 `PASS ObservabilityDemo`。示例不连接真实 APM 系统。

## 7. 实战练习

1. 构造一次请求的 span 树（root → db → mq），断言父子关系与耗时；
2. 日志带 TraceId，按 TraceId 过滤只取该请求日志；
3. 100 次请求 8 次错误，断言错误率 8%；
4. 90 个 10ms + 10 个 900ms，断言 P50=10、P95=900；
5. 断言错误率 > 5% 与 P99 > 500ms 各触发一条告警。

## 8. 常见问题

- 日志不带 TraceId，跨服务无法串起来。
- 只看平均耗时，忽略 P99 长尾。
- 告警阈值拍脑袋，导致狼来了或漏报。
- 压测没有记录环境与数据量，结果不可复现。
- 把"接受请求速率"当"成功业务吞吐"（库存卖完后全是拒绝）。

## 9. 性能与风险

采样（trace 采样）减少开销但可能漏掉慢请求；MDC 需在线程池中传递（否则子线程无 TraceId）。高基数标签（userId/orderId）导致指标爆炸。日志量过大影响性能与磁盘。告警要配抑制/聚合。

## 10. 面试问题

1. TraceId 的作用？答：串联一次请求的所有 span 与日志。
2. P95/P99 的意义？答：长尾延迟，平均值掩盖不了。
3. 可观测三支柱？答：日志、指标、链路。
4. 压测报告必须包含什么？答：环境、数据、并发、时长、指标、瓶颈依据。
5. 线程池里 TraceId 丢失怎么办？答：手动传递 MDC（或 TTL）。

## 11. 验收标准

示例通过；独立练习能构造 trace 树、算分位、配告警；能写出可复现的压测报告模板。

## 12. 参考资料

- [OpenTelemetry 文档](https://opentelemetry.io/docs/)
- [Google SRE Book：监控](https://sre.google/sre-book/monitoring-distributed-systems/)