---
title: 事务性幂等与请求指纹
id: dist-idempotency
category: distributed-system
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["db-jdbc", "mysql-lock"]
tags: ["Idempotency", "Fingerprint", "Lease"]
estimated_hours: 4
---

# 事务性幂等与请求指纹

## 1. 学习目标

设计幂等记录状态机（CLAIMED/SUCCEEDED/FAILED_RETRYABLE）；用请求指纹区分"同键不同参"；理解**两种实现路径的取舍**（幂等记录与业务放**同一事务** / 独立 claim 事务）；能处理"租约过期"与"业务成功但结果回写失败"两种窗口；知道业务唯一键是最后防线。

## 2. 前置知识

`db-jdbc`：[JDBC 与本地事务](../../04-database/mysql/jdbc/db-jdbc.md)；`mysql-lock`：[行锁、死锁与条件更新](../../04-database/mysql/lock/mysql-lock.md)。

## 3. 核心概念

- **幂等键**：`user_id + request_id` 或 `channel + transaction_id`；必须唯一。
- **请求指纹**：对业务参数（sku、数量、金额）做规范化哈希；同键不同指纹 → 冲突（409），不能回放。
- **状态机**：`CLAIMED` → `SUCCEEDED` / `FAILED_RETRYABLE` / `FAILED_TERMINAL`。
- **claim 与业务分离（一种常用选择，不是唯一正确做法）**：claim 用独立短事务提交；业务失败回滚不会把 claim 一起回滚。**同一事务**也能实现有效幂等：幂等记录与业务结果/唯一键在同一事务提交，原子性更直接，但要求业务本身可重入、并发控制更严（详见 §4）。
- **租约**：`lease_until` 防止崩溃后永久卡住；但**租约过期只触发恢复核查，不是直接重入**。
- **恢复核查**：先按业务唯一键反查是否已成功；已成功则回填，未成功才允许重执行。
- **业务唯一键**：`orders.uk(user_id, request_id)` 兜底，即使幂等记录异常也不会重复下单。

## 4. 底层原理

唯一索引是并发下的最终判定：两个并发请求只有一个能插入成功，另一个走查询分支。**两种设计都成立，按场景选**：

- **同一事务（幂等记录 + 业务一起提交）**：业务失败回滚会一起回滚，不会留脏 claim；但回滚后并发第二请求看不到「处理中」→ 它会重新执行，所以业务本身必须可重入、由业务唯一键或数据库约束兜底（否则「先查后插」的窗口会放大）。优点是成功/失败语义干净，不需要「处理中」状态。
- **独立 claim 事务**：能显式暴露 `IN_PROGRESS` 并用租约处理执行者崩溃；代价是留下「业务已成功、幂等记录未写」的回写窗口，需要恢复核查（反查业务）修复，而不是靠定时重入。

关键不是规定用哪一种，而是把 **状态机、事务边界、并发行为和恢复机制** 讲清楚。唯一索引是两者的共同底线，业务表带唯一键时即使幂等记录异常也不会重复下单。

## 5. 执行流程

请求 → 规范化参数指纹 → claim（插入 CLAIMED 或读取已有）→ 分支：ACQUIRED 执行业务 / REPLAY 回放 / IN_PROGRESS 返回处理中 / CONFLICT 冲突 / NEEDS_RECOVERY 恢复核查 → 业务成功回写 SUCCEEDED + 响应快照。

## 6. 代码示例

[IdempotencyDemo.java](../examples/IdempotencyDemo.java)：首次 claim + 执行、重复请求 REPLAY、同键不同参 CONFLICT、并发处理中、租约过期走恢复核查、恢复后重新执行、业务已成功时回填、业务唯一键兜底。

```powershell
java 07-distributed-system/examples/IdempotencyDemo.java
```

期望 `PASS IdempotencyDemo`。

## 7. 实战练习

1. 首次请求 claim 成功并创建订单；重复请求返回同一订单且不重复执行；
2. 同 requestId 不同数量 → CONFLICT；
3. 并发第二个请求 → IN_PROGRESS；
4. 租约过期 → NEEDS_RECOVERY（不是直接重入）；
5. 业务成功但记录未回写 → 恢复核查通过反查回填；业务唯一键防重复订单。

## 8. 常见问题

- 不存请求指纹，同 requestId 不同参数被回放成错误结果。
- 幂等键只含 requestId 不含用户/租户 → 跨用户碰撞。
- 租约过期直接重入 → 业务已成功被再次执行。
- 只在应用层判重，不加数据库唯一约束 → 并发下仍重复。
- 支付回调只用 requestId 做幂等 → 渠道没有 requestId。

## 9. 性能与风险

幂等记录表会增长，需要 TTL/清理策略；指纹计算要规范化（金额用字符串）。高并发同一幂等键会形成热点行锁。幂等记录与响应快照要脱敏。不要用 Redis 存幂等作为唯一保障（会丢）。

## 10. 面试问题

1. 幂等键和请求指纹的关系？答：键标识请求，指纹识别同键不同参。
2. 为什么 claim 要与业务事务分开？答：失败回滚不丢"处理中"状态。
3. 租约过期怎么办？答：恢复核查，反查业务是否成功。
4. 幂等的最后防线是什么？答：数据库唯一约束。
5. 支付回调的幂等键？答：`channel + transaction_id`。

## 11. 验收标准

示例通过；独立练习覆盖 REPLAY/CONFLICT/IN_PROGRESS/恢复核查与唯一键兜底；能设计幂等表结构。

## 12. 参考资料

- [Stripe API：Idempotency](https://docs.stripe.com/api/idempotent_requests)
- [MySQL 文档：唯一约束](https://dev.mysql.com/doc/refman/8.0/en/constraint-primary-key.html)