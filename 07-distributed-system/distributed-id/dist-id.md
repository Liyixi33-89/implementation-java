---
title: 全局 ID 与时钟回拨
id: dist-id
category: distributed-system
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-types"]
tags: ["Snowflake", "Distributed ID", "Clock"]
estimated_hours: 4
---

# 全局 ID 与时钟回拨

## 1. 学习目标

解释雪花算法的位布局（时间戳 + 数据中心 + 机器 + 序列）与可解码性；处理时钟回拨（小幅等待、大幅报错）；说出 UUID/雪花/号段/Redis INCR 四种方案的取舍；知道 workerId 分配与时钟同步的重要性。

## 2. 前置知识

`java-types`：[类型、数值与转换](../../01-java-core/syntax/java-types.md)。

## 3. 核心概念

- **雪花 ID**：`41 位时间戳 + 5 位数据中心 + 5 位机器 + 12 位序列`（共 63 位，符号位 0），趋势递增、可解码。
- **时钟回拨**：NTP 校时或机器重启导致当前时间 < 上次生成时间。小幅回拨可等待追平；大幅回拨直接报错（防止重复）。
- **workerId 分配**：必须唯一（配置中心/ZooKeeper/数据库），冲突会导致 ID 重复。
- **号段模式**：从数据库/Redis 批量取号（如 1000 个），本地递增，用尽再取；简单可控但可能有号段浪费。
- **Redis INCR**：单调递增，依赖 Redis 持久化与主从。
- **UUID**：本地生成无网络，但无序、占空间、对索引不友好。
- **业务 ID**：如订单号可拼时间+机器+序列，注意可读性与安全性（可枚举）。

## 4. 底层原理

雪花算法依赖时钟单调性：同一毫秒内靠序列递增保证唯一，序列用尽则等待下一毫秒。时钟回拨会破坏"时间戳递增 → ID 递增"的假设，可能生成与历史重复 ID。处理策略：回拨 ≤ 某阈值（如 5ms）自旋等待追平；超过阈值抛异常并告警。位运算拼接：`(ts << 22) | (dc << 17) | (worker << 12) | seq`。

## 5. 执行流程

`nextId(now)` → 若 `now < lastTimestamp`：小幅回拨等待追平或大幅抛错 → 同毫秒序列 +1（用尽等下一毫秒）→ 不同毫秒序列归 0 → 位运算拼接 → 更新 `lastTimestamp`。

## 6. 代码示例

[DistributedIdDemo.java](../examples/DistributedIdDemo.java)：1000 个 ID 唯一、解码出 worker/datacenter/时间戳、同毫秒序列递增、小幅回拨等待追平、大幅回拨报错、不同 worker 不冲突、号段 2500 个需 3 次分配、Redis INCR 递增、四种方案取舍。

```powershell
java 07-distributed-system/examples/DistributedIdDemo.java
```

期望 `PASS DistributedIdDemo`。

## 7. 实战练习

1. 生成 1000 个 ID 断言唯一；
2. 解码某个 ID 还原出 workerId、datacenterId、时间戳；
3. 同一毫秒生成 3 个 ID 断言递增且序列为 2；
4. 构造 2ms 回拨断言等待追平并继续生成；构造 10ms 回拨断言抛异常；
5. 号段模式生成 2500 个 ID 断言分配 3 次、ID 唯一。

## 8. 常见问题

- workerId 冲突导致 ID 重复（必须唯一分配）。
- 时钟回拨未处理 → 重复或倒退。
- 序列位不够用（单毫秒上限 4096），高并发需调整位布局。
- 号段模式重启后重复（需要持久化当前号段位置）。
- Redis INCR 主从切换可能回退（依赖持久化配置）。

## 9. 性能与风险

本地生成（雪花/UUID）无网络开销；号段/Redis 需访问存储。雪花依赖时钟，容器环境需确保时间同步；ID 可解码可能泄露时间与机器信息（对外可考虑混淆）。时间戳起点（epoch）越早可用年限越长。

## 10. 面试问题

1. 雪花算法的结构？答：41 位时间 + 10 位机器 + 12 位序列。
2. 时钟回拨怎么处理？答：小幅等待，大幅报错。
3. 什么是号段模式？答：批量取号本地发号。
4. UUID 的缺点？答：无序、占空间、索引不友好。
5. 如何保证 workerId 唯一？答：配置中心/ZK/数据库分配。

## 11. 验收标准

示例通过；独立练习覆盖唯一性、解码、回拨、worker 隔离与号段；能对比四种方案。

## 12. 参考资料

- [Twitter Snowflake](https://github.com/twitter-archive/snowflake)
- [美团：Leaf 分布式 ID](https://tech.meituan.com/2019/03/07/transform.html)