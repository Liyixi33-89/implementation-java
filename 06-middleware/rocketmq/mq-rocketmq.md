---
title: RocketMQ 5 消费与可靠投递
id: mq-rocketmq
category: middleware
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["db-jdbc"]
tags: ["RocketMQ", "MQ", "Reliability"]
estimated_hours: 4
---

# RocketMQ 5 消费与可靠投递

## 1. 学习目标

说清消息丢失三环节（生产、Broker、消费）各自的保障；理解消费失败重试与死信队列；知道"至少一次"必然导致重复消费，需幂等；能用顺序键与延迟消息解决具体业务问题；会处理积压与乱序。

## 2. 前置知识

`db-jdbc`：[JDBC 与本地事务](../../04-database/mysql/jdbc/db-jdbc.md)。

## 3. 核心概念

- **三环节**：生产端（同步发送判断结果 + 重试 + 本地消息表兜底）、Broker（持久化 + 刷盘 + 主从复制）、消费端（处理成功后确认，失败重试）。
- **重复消费**：网络超时/重投/重试必然导致重复，消费端必须幂等（按消息 ID 或业务唯一键）。
- **死信队列**：重试超过上限后进入 `%DLQ%`，需人工巡检，不能自动重放。
- **顺序消息**：按顺序键（如 `orderNo`）路由到同一队列 + 消费端顺序消费；重试队列会打乱顺序，消息还需带版本号。
- **延迟消息**：定时投递（精度到秒），用于订单超时取消；必须配 DB 扫描兜底。
- **积压**：消费慢或消费停；扩消费实例受队列数限制；消费端要有有限重试 + 熔断。
- **5.x 版本差异**：要区分**具体版本与 SDK**——
  - 旧 SDK（4.x remoting，`rocketmq-client`）：`DefaultMQPushConsumer` + `ConsumeConcurrentlyStatus`（`CONSUME_SUCCESS`/`RECONSUME_LATER`），消费重试由 `setMaxReconsumeTimes`（默认 16）控制，重试进入 `%RETRY%<consumerGroup>`；
  - 新 SDK（5.x gRPC / `rocketmq-client-java`，以及 `rocketmq-client` 5.x 里的 `SimpleConsumer`/`PushConsumer`）：返回 `ConsumeResult`（如 `SUCCESS`/`FAILURE`），重试策略是 `setMaxAttempts`；`rocketmq-client` 5.x 仍保留 remoting 的 `DefaultMQPushConsumer` 兼容接口；
  - **两种 SDK 的重试配置、队列/消费者组管理、错误码都不同**，不能只写「5.x 用 ConsumeResult」；先确认你项目依赖的 artifact 与版本。

## 4. 底层原理

生产端把消息写入 Broker 的 CommitLog（顺序写），按 Topic/Queue 索引；消费端按 ConsumerGroup 拉取，处理成功才提交位点。失败进入重试队列，超过 `maxReconsumeTimes` 进入死信。顺序消息要求生产者按 key 选择同一队列、消费者按队列顺序单线程处理。延迟消息在 5.x 用定时投递，实际精度为秒级并可能有抖动。

## 5. 执行流程

发送（同步、判断结果、失败重试）→ Broker 持久化 → 消费（拉取、业务处理、幂等检查）→ 成功确认 / 失败重试 → 超限进死信。顺序：按 key 入同一队列。延迟：定时投递后走同样流程。

## 6. 代码示例

[RocketMqDemo.java](../examples/RocketMqDemo.java)：发送失败（Broker 不可用不能假装成功）、失败重试直到成功、超限进死信（初始 + 3 次重试）、重复 msgId 幂等、同 key 落同一队列且顺序一致、延迟消息到点投递、版本号丢弃旧事件。

```powershell
java 06-middleware/examples/RocketMqDemo.java
```

期望 `PASS RocketMqDemo`。示例是语义模拟，未连接真实 Broker。

## 7. 实战练习

1. Broker 不可用时发送应抛异常，不能返回成功；
2. 消费前 2 次失败后成功，断言共尝试 3 次且不进死信；
3. 一直失败，断言初始 + 3 次重试后进入死信；
4. 同一 msgId 重复投递 2 次，断言业务只生效 1 次；
5. 同 key 发送 10 条，断言都在同一队列且顺序一致；延迟消息未到时间不投递。

## 8. 常见问题

- 生产端不判断发送结果/不同步发送，消息丢了不知道。
- 消费端先 ACK 再处理，处理失败消息丢失。
- 不做幂等，重试导致重复下单。
- 死信自动重放打垮下游（先排查再人工重放）。
- 延迟消息当定时器，丢了就不取消（必须有 DB 扫描任务）。

## 9. 性能与风险

同步发送每次等确认，吞吐低于异步批量；可靠性优先时用同步。消费端有限重试 + 退避避免重启风暴。大消息（>4MB）会被拒绝或需要压缩。积压时临时扩容受 Topic 队列数限制。消息堆积要告警。

## 10. 面试问题

1. 如何保证消息不丢失？答：生产判断结果+重试，Broker 持久化，消费手动确认。
2. 为什么会重复消费？如何解决？答：重试/超时重投；消费端幂等。
3. 如何保证顺序消费？答：按 key 路由到同一队列 + 顺序消费 + 版本号。
4. 消息积压怎么处理？答：消费慢扩实例/消费停查日志，受队列数限制。
5. 延迟消息能替代定时任务吗？答：不能，需 DB 扫描兜底。

## 11. 验收标准

示例通过；独立练习覆盖发送失败、重试、死信、幂等、顺序与延迟；能画出可靠性链路。

## 12. 参考资料

- [RocketMQ 文档](https://rocketmq.apache.org/docs/)
- [RocketMQ 5.x 消息重试与死信](https://rocketmq.apache.org/docs/bestPractice/01bestpractice/)