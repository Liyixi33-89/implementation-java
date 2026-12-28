---
title: Kafka 模型比较
id: mq-kafka
category: middleware
level: extension
content_status: reviewed
verification: verified
priority: low
prerequisites: ["mq-rocketmq"]
tags: ["Kafka", "Partition", "Offset", "ConsumerGroup"]
estimated_hours: 4
---

# Kafka 模型比较

## 1. 学习目标

对比 Kafka 的“分区追加日志 + 消费组独立位点”与 RocketMQ 队列模型的异同；解释“先业务落库再提交 offset”崩溃窗口导致的重复投递，并能用业务幂等键收敛；说明分区内有序而跨分区不保序的约束。

## 2. 前置知识

`mq-rocketmq`：[RocketMQ 5 消费与可靠投递](../rocketmq/mq-rocketmq.md)。

## 3. 核心概念

- **Topic 与 Partition（分区）**：Topic 划分为多个只追加（append-only）的有序日志分区；消息进入固定分区后分配单调递增的 offset。
- **Consumer Group（消费组）**：组内每个分区同一时刻只能由一个消费者实例消费；不同消费组互不干扰、各自维护消费位移。
- **Offset（位点）**：记录消费进度（如 `__consumer_offsets`）；支持按位移重置回溯历史消息。
- **Rebalance（重平衡）**：消费组实例数、订阅变化、分区数变化、心跳/`max.poll.interval.ms` 超时时重新分配分区归属；**只有被撤销/新分配的分区暂停与重放**（eager 协议下全组重新分配，cooperative 只动受影响分区），窗口可能出现短暂停顿或重复消费。

## 4. 底层原理

Kafka 3.x 默认以分段日志文件（`.log` + `.index`）顺序追加写入磁盘并依赖 OS PageCache 与 `sendfile` 零拷贝提升吞吐；副本通过 ISR（In-Sync Replicas）配合 `acks=all` 与 `min.insync.replicas` 保证写入持久性。与 RocketMQ 不同，Kafka 早期把大部分消费状态（拉取位点、重试与死信路由）交给客户端与业务处理：没有原生的多级定时延迟队列，死信通常由应用捕获后显式发往 DLQ Topic；业务侧若开启自动提交 `enable.auto.commit=true`，则可能在业务未完成前提前提交位点导致丢消息，而关闭自动提交改手动提交又必然面对“业务成功、提交 offset 前宕机”造成的至少一次重复投递。

## 5. 执行流程

1. 生产路径：按消息 key 哈希路由到目标分区并顺序追加；设置 `acks=all` 与幂等生产者减少分片内乱序与网络重试重复。
2. 正常消费：消费组实例从各自负责的分区按 `offset` 拉取消息 → 在业务存储校验幂等写入 → 成功后手动提交 `offset + 1`。
3. 崩溃恢复：若业务已落库但未提交 `offset` 即宕机，重启或 Rebalance 后从旧位点重放；业务侧按 `eventId` 幂等校验后确认同一结果，再推进位点。
4. 冲突路径：同一 `eventId` 携带不同业务载荷直接报错拦截，不覆盖既有业务状态。

## 6. 代码示例

[KafkaDemo.java](../examples/KafkaDemo.java)：演示分区顺序追加、两个独立消费组（`points` 与 `audit`）各自维护进度、提交 offset 前崩溃导致的重复投递与幂等收敛、以及同 eventId 不同载荷冲突拦截。

```powershell
java 06-middleware/examples/KafkaDemo.java
```

期望输出 `PASS KafkaDemo: partition offsets, independent groups, crash and replay`。示例为内存模型，未连接真实 Kafka 集群。

## 7. 实战练习

1. 在 `KafkaDemo` 增加消费者实例扩容导致的分区迁移场景，验证未提交 offset 的分区转移给新实例后不会重复累加积分；
2. 对比 `enable.auto.commit=true` 时的风险：构造一个“拉取后提前提交位点，处理中抛出异常”的反例，观察消息丢失；
3. 梳理从 RocketMQ 切换到 Kafka 时，延迟消息、消息过滤（Tag）和死信队列分别需要怎么补齐。

## 8. 常见问题

- **消费组实例数大于分区数**：多余实例处于空闲，无法再提升单组并发度（并发上限等于分区数）。
- **误用异步提交或自动提交**：自动提交在后台按周期推进 offset，业务抛异常或异步线程池未跑完就会丢数据。
- **跨分区期望全局有序**：只有一个分区才能保证全局有序，按业务键（如 `orderId`）作分区键只能保证同订单有序。

## 9. 性能与风险

Kafka 依赖顺序写和批处理（`batch.size`、`linger.ms`），高吞吐日志与事件流场景优势明显；但若单 Topic 分区数过多，会增加文件句柄、控制器元数据和 Rebalance 开销。未按业务主键幂等收敛时，任何 Rebalance 或网络抖动都会造成重复入账或重复发券。

## 10. 面试问题

1. Kafka 和 RocketMQ 在消息模型、延迟消息和死信处理上有什么差异？
   - 答题要点：Kafka 分区追加日志+客户端管理重试/DLQ，适合高吞吐流；RocketMQ 原生多级延迟、Tag 过滤和完善的重试/DLQ Topic，适合电商交易链路。
2. 为什么说关闭自动提交也无法实现开箱即用的“恰好一次业务生效”？
   - 答题要点：业务 DB 提交与 Kafka 位点提交分属不同存储，除非把 offset 存在同一业务库事务里，否则总有提交间隙，需配合消费端幂等。
3. Rebalance 发生时会有什么影响？
   - 答题要点：**Rebalance 不是整个消费组「Stop-The-World」**——按协议（Eager 或 Cooperative Sticky）被重新分配的分区会先被撤销/暂停（eager 会全组重新分配，cooperative 只撤销受影响分区），旧 owner 停止拉取这些分区；未被撤销的分区在 cooperative 下可以继续消费。影响主要在协调期间的分区暂停、延迟抖动、以及未提交位点导致的重复消费；`max.poll.interval.ms` 超时或消费处理过久也会触发踢出组。

## 11. 验收标准

- 示例 `KafkaDemo.java` 编译运行通过；
- 能讲清分区、消费组、offset 提交时机与幂等收敛之间的关系；
- 能对比 RocketMQ 与 Kafka 的选型边界，不虚构压测吞吐数字。

## 12. 参考资料

- [Apache Kafka Documentation: Design & Semantics](https://kafka.apache.org/documentation/#design)
- [Apache Kafka Documentation: Consumer Configs](https://kafka.apache.org/documentation/#consumerconfigs)
