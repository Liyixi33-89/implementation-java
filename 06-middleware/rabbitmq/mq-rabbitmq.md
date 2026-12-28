---
title: RabbitMQ 模型比较
id: mq-rabbitmq
category: middleware
level: extension
content_status: reviewed
verification: verified
priority: low
prerequisites: ["mq-rocketmq"]
tags: ["RabbitMQ", "AMQP", "Exchange", "Ack"]
estimated_hours: 4
---

# RabbitMQ 模型比较

## 1. 学习目标

说清 AMQP 中 Exchange（交换机）、Binding（绑定键）与 Queue（队列）的路由分工；区分生产端 `publisher confirm`（到达 Broker）与 `mandatory return`（无匹配队列退回）；掌握消费端 `prefetch`（QoS）流控、`basicAck` 与通道断开重入队后的幂等处理。

## 2. 前置知识

`mq-rocketmq`：[RocketMQ 5 消费与可靠投递](../rocketmq/mq-rocketmq.md)。

## 3. 核心概念

- **Exchange 与 Binding**：生产者把消息发给 Exchange（Direct/Topic/Fanout），由绑定规则决定投递到哪些 Queue。
- **Publisher Confirm 与 Return**：Confirm 表示 Broker 已接收消息；开启 `mandatory=true` 时，若没有任何队列匹配路由键会触发 Return 回调退回。
- **Delivery Tag 与 Ack**：Broker 按单个 Channel 分配递增的投递编号（`deliveryTag`）；它是通道级临时编号，**不是全局业务幂等键**。
- **Prefetch Count（QoS）**：限制**单个消费者通道（channel）**上同时处于未确认（`unacked`）状态的最大消息数（`basic.qos` 的 scope 默认是 per-channel；RabbitMQ 支持 `global` 标志但语义在 AMQP 0-9-1 里有坑，通常仍按 channel 生效）；避免慢消费者被一次性灌爆内存。注意：**它是「通道级」而不是「队列级」或「全局消费者级」**，同一连接上不同 channel 各自独立计数。

## 4. 底层原理

RabbitMQ 基于 AMQP 0-9-1 协议实现消息在内存/磁盘队列中的推进与确认：消息一旦被消费者 `ack` 即从队列移除（不像 Kafka 保留日志供其他组反复按位点回溯；若需多系统各自独立消费同一事件，应各自绑定独立 Queue 到同一个 Exchange）。当消费者处理中通道断开或显式 `nack(requeue=true)` 时，处于 `unacked` 的消息会重新入队等待下次投递。**重入队消息不保证总回到队列头部**（RabbitMQ 3.x 起 requeue 尽量放回原位，但在有多个消费者/并发投递时位置可能变化；官方文档明确不保证 FIFO 次序），因此消费者在重试时可能收到曾部分处理成功的消息，必须依据消息体内的业务 `eventId` 先查业务状态再决定是否 `ack`。

## 5. 执行流程

1. 生产发送：消息指定 `routingKey` 发往 Exchange → 若无绑定队列且 `mandatory=true`，返回 `confirmed=true, returned=true` 告警/落库；有绑定则入各目标队列。
2. 消费流控：通道以 `prefetch=1` 取走一条进入 `inFlight`（`unacked`），未 ack 前不能继续取下一条。
3. 断线重投：业务处理成功但 `ack` 前通道关闭 → 消息重新入队（**位置不保证回到头部**）→ 新通道取出后先核对业务 `eventId` 是否已落地，避免重复生单后再 `ack(deliveryTag)`。
4. 异常确认：重复对已释放或不存在的 `deliveryTag` 执行 ack 会触发通道异常。

## 6. 代码示例

[RabbitMqDemo.java](../examples/RabbitMqDemo.java)：演示 Direct Exchange 多队列绑定、无匹配路由时 `confirm=true` 但触发 `return`、单通道 `prefetch=1` 上限、通道关闭重入队、以及重投后按业务 `eventId` 幂等核查再 ack 的完整过程。

```powershell
java 06-middleware/examples/RabbitMqDemo.java
```

期望输出 `PASS RabbitMqDemo: direct routing, return, prefetch, ack and requeue`。示例为单机内存队列模型，未连接真实 RabbitMQ Broker。

## 7. 实战练习

1. 在 `RabbitMqDemo` 上增加 Topic 通配符路由（如 `order.*` 与 `order.#`）或死信交换机（DLX）转发逻辑；
2. 修改 `prefetch` 从 1 到 3，构造两个消费者消费速度不一致的场景，验证合理 `prefetch` 对公平分发的影响；
3. 分析：为什么 `basicReject(requeue=true)` 若遇毒消息会引发死循环打满 CPU？应该如何转死信队列？

## 8. 常见问题

- **把 `deliveryTag` 当成业务幂等键**：断线重连后新的 Channel 会重新从 1 分配 `deliveryTag`，必须用业务字段/messageId 幂等。
- **收到 Publisher Confirm 就以为入队成功**：`confirm` 只确认到达交换机，不检查路由是否命中队列，必须配合 `mandatory` + ReturnCallback。
- **未设置 `prefetch` 使用默认无限推流**：单消费者把百万条积压消息全拉到内存 `unacked` 区域导致 OOM。

## 9. 性能与风险

RabbitMQ 路由能力灵活（适合任务分发、路由规则复杂的内部事件），但队列堆积大量未确认消息或开启全镜像高可用队列时，内存压力和网络同步开销明显高于 Kafka/RocketMQ 顺序日志文件模型。生产中应设置队列最大长度与死信交换机，防止毒消息长期重入队阻塞正常队列。

## 10. 面试问题

1. Exchange 的 Direct、Topic、Fanout 三种类型各适合什么场景？
   - 答题要点：Direct 精确匹配 routingKey；Topic 模式通配符按事件主题分流；Fanout 广播到所有绑定队列（不同下游各建独立队列）。
2. RabbitMQ 如何确保消息从生产到消费不丢失？
   - 答题要点：开启 Publisher Confirm + Return 检查、Exchange/Queue/Message 持久化、消费端关闭 autoAck 并手动 ack、业务侧按幂等键防重。
3. 为什么不建议把 Kafka 当任务队列，或者用 RabbitMQ 存长时间海量事件日志？
   - 答题要点：模型设计差异——RabbitMQ 确认即删、强调路由与精细流控；Kafka 保留分段日志、支持多消费组独立位点回溯与高吞吐顺序 IO。

## 11. 验收标准

- 示例 `RabbitMqDemo.java` 编译运行通过；
- 能讲清 Confirm 与 Return 各自负责的阶段、`prefetch` 作用及断线重入队幂等要点；
- 能对比 RabbitMQ 与 RocketMQ/Kafka 的适用场景。

## 12. 参考资料

- [RabbitMQ Documentation: AMQP 0-9-1 Model Explained](https://www.rabbitmq.com/tutorials/amqp-concepts)
- [RabbitMQ Documentation: Consumer Acknowledgements and Publisher Confirms](https://www.rabbitmq.com/docs/confirms)
