---
title: Outbox、补偿与对账
id: dist-consistency
category: distributed-system
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["mq-rocketmq", "dist-idempotency"]
tags: ["Outbox", "Consistency", "Reconcile"]
estimated_hours: 4
---

# Outbox、补偿与对账

## 1. 学习目标

理解 Transactional Outbox 如何解决"业务成功但消息没发/消息发了但业务回滚"；会用短事务 claim + 租约 + owner 条件确认保证至少一次投递；知道消费端必须幂等；能设计对账任务发现缺失/未消费事件并补偿。

## 2. 前置知识

`mq-rocketmq`：[RocketMQ 5 消费与可靠投递](../../06-middleware/rocketmq/mq-rocketmq.md)；`dist-idempotency`：[事务性幂等与请求指纹](../idempotency/dist-idempotency.md)。

## 3. 核心概念

- **Outbox**：业务表和 `outbox_event` 表在**同一个本地事务**写入；消息由独立发布器从表里取出投递。
- **短事务 claim**：`UPDATE ... SET status='CLAIMED', owner=?, lease_until=? WHERE status IN ('PENDING','CLAIMED 过期')`；提交后释放行锁再做网络发送。
- **租约**：发送失败/进程宕机后，租约过期可被其他实例重新 claim。
- **owner 条件确认**：`UPDATE ... SET status='PUBLISHED' WHERE id=? AND owner=? AND status='CLAIMED'`，防止过期 worker 误标。
- **至少一次**：发送成功但确认前宕机 → 重新 claim 再发一次；不能承诺恰好一次。
- **消费端幂等**：按 `event_id` 去重；重复投递返回成功但不重复生效。
- **对账**：业务表 vs 事件表 vs 消费结果，找出 MISSING/NOT_CONSUMED 并补偿重投。
- **FAILED 事件**：超过重试上限，**不自动重新 claim**，需人工处理。

## 4. 底层原理

本地事务保证业务与事件一起提交或一起回滚，消除了"业务成功消息没发"的窗口（消息未发只是事件还在 PENDING，发布器会补发）。发布器与数据库之间用"状态 + 租约"做协调：claim 是短事务，发送在事务外，确认是短事务（带 owner 条件的乐观锁）。因为发送可能成功而确认失败，所以投递语义是至少一次，必须靠消费端幂等收敛。对账是最后一道防线，定期检查三方状态。

## 5. 执行流程

业务事务（写业务 + 写 PENDING 事件）→ 发布器 claim（CLAIMED + 租约）→ 事务外发送 MQ → 确认（PUBLISHED，owner 条件）→ 消费端按 eventId 幂等处理 → 对账（MISSING/NOT_CONSUMED → 补偿）。

## 6. 代码示例

[ConsistencyDemo.java](../examples/ConsistencyDemo.java)：业务与 Outbox 同事务、claim 带租约且租约内不被重复 claim、错误 owner 不能确认、租约过期被重新 claim（至少一次）、旧 worker 确认被拒、消费端按 eventId 幂等、对账发现缺事件与未消费、补偿重投后一致、FAILED 事件不自动 claim。

```powershell
java 07-distributed-system/examples/ConsistencyDemo.java
```

期望 `PASS ConsistencyDemo`。

## 7. 实战练习

1. 写业务后断言同时有 PENDING 事件；
2. claim 后状态为 CLAIMED 且带租约；租约内其它 worker claim 不到；
3. 错误 owner 确认失败、正确 owner 成功；
4. 模拟"发送成功但确认前宕机"，租约过期后重新 claim，旧 worker 确认失败；
5. 对账发现 MISSING_OUTBOX 与 NOT_CONSUMED，补偿重投后无差异；FAILED 事件不被自动 claim。

## 8. 常见问题

- 事务里直接发 MQ（发送成功但事务回滚 → 脏消息）。
- 发布器用长事务包住网络发送（连接池耗尽、锁等待）。
- 确认不带 owner 条件 → 过期 worker 误标。
- 认为 Outbox 能保证恰好一次（实际至少一次）。
- 消费端不幂等导致重复生效。

## 9. 性能与风险

Outbox 表会增长，需归档/清理已发布事件。发布器多实例要避免重复 claim（条件更新/`SKIP LOCKED`）。高吞吐下 claim 批量大小与租约时长要压测确定。对账任务要 dry-run 并有修复审计。

## 10. 面试问题

1. Outbox 解决什么问题？答：业务与消息的一致（避免消息丢失/脏消息）。
2. 为什么 claim 要短事务？答：不在事务内做网络调用。
3. 为什么是至少一次投递？答：发送成功但确认失败会重发。
4. 如何保证消费不重复生效？答：消费端按 eventId 幂等。
5. 对账怎么做？答：比对业务表/事件表/消费结果，发现缺失并补偿。

## 11. 验收标准

示例通过；独立练习覆盖 claim 租约、owner 确认、至少一次、消费幂等与对账；能画出 Outbox 时序图。

## 12. 参考资料

- [microservices.io：Transactional Outbox](https://microservices.io/patterns/data/transactional-outbox.html)
- [MySQL 文档：SELECT ... FOR UPDATE SKIP LOCKED](https://dev.mysql.com/doc/refman/8.0/en/innodb-locking-reads.html)