---
title: 预扣状态、恢复与重建
id: dist-design
category: distributed-system
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["dist-consistency", "dist-breaker"]
tags: ["Reservation", "Recovery", "System Design"]
estimated_hours: 4
---

# 预扣状态、恢复与重建

## 1. 学习目标

设计库存预扣状态机（RESERVED → CONFIRMED / RELEASED / EXPIRED）并保证幂等；用超时扫描释放未确认预扣；能从业务事实重建库存缓存且与增量结果一致；知道状态机要防重复回补、防超卖。

## 2. 前置知识

`dist-consistency`：[Outbox、补偿与对账](../consistency/dist-consistency.md)；`dist-breaker`：[熔断、超时与隔离](../circuit-breaker/dist-breaker.md)。

## 3. 核心概念

- **预扣（reservation）**：下单先冻结库存（`available -= qty`），支付成功再确认，失败/超时释放。
- **状态机**：`RESERVED` → `CONFIRMED`（支付成功）/ `RELEASED`（取消/失败）/ `EXPIRED`（超时）；终态不可再流转（重复确认幂等、重复释放拒绝）。
- **幂等**：同一预扣 ID 重复确认返回幂等成功，不重复扣减；重复释放不重复回补。
- **超时释放**：`RESERVED` 超过支付时限 → 扫描任务批量 `EXPIRED` 并回补库存。
- **重建**：从业务事实表（预扣记录最终状态）重算可用库存，结果应与增量操作一致（用于缓存/库存对账）。
- **不超卖**：扣减用条件更新（`available >= qty`）或数据库行锁，不能用"先查后改"。
- **恢复**：进程宕机后靠状态机 + 扫描任务补全（不是靠内存）。
- **释放与退货**：已确认预扣是否可释放由业务规则决定；若允许（退货）必须回补且幂等。

## 4. 底层原理

可用库存 = 总库存 − 所有"占用中"状态（RESERVED/CONFIRMED）的预扣数量。状态机保证每次迁移只有一种路径：确认只从 RESERVED 迁移，释放只回补一次。条件更新 `UPDATE ... SET available = available - ? WHERE sku = ? AND available >= ?` 由数据库保证原子性，影响行数为 0 表示库存不足。重建逻辑是纯函数：扫描全部预扣记录按状态汇总，天然幂等，适合定期校验与缓存回填。

## 5. 执行流程

下单 → 预扣（条件更新，失败返回库存不足）→ 支付成功 → 确认（幂等）→ 履约。取消/失败 → 释放（回补一次）。超时未支付 → 扫描任务置 EXPIRED 并回补。重建任务：从预扣记录重算库存并对比。

## 6. 代码示例

[SystemDesignDemo.java](../examples/SystemDesignDemo.java)：预扣成功减库存、库存不足拒绝且不扣减、确认与重复确认幂等、释放回补、重复释放拒绝、超时扫描释放并回补、不存在预扣 NOT_FOUND、重建结果与增量一致、100 次预扣恰好成功 10 次不超卖。

```powershell
java 07-distributed-system/examples/SystemDesignDemo.java
```

期望 `PASS SystemDesignDemo`。

## 7. 实战练习

1. 预扣 3 件后可用库存从 5 变 2；再预扣 5 件应 `INSUFFICIENT_STOCK` 且库存仍为 2；
2. 确认后重复确认返回 `IDEMPOTENT_OK`，库存不再变化；
3. 释放后重复释放返回 `ALREADY_RELEASED`，库存不重复回补；
4. 预扣后不确认，超时扫描后 `EXPIRED` 且库存回补；之后再释放仍拒绝；
5. 用预扣记录重建库存，断言与增量结果一致；100 次并发预扣 10 件库存恰好成功 10 次。

## 8. 常见问题

- 先查库存再扣减（并发超卖）。
- 释放回补没有幂等保护 → 库存凭空变多。
- 超时释放与用户支付并发 → 需要确认与过期互斥（条件更新/状态机 CAS）。
- 状态机缺少终态检查（EXPIRED 后还能 CONFIRMED）。
- 重建逻辑与增量逻辑不一致 → 库存永远对不上。

## 9. 性能与风险

热点 SKU 并发争抢严重（可分段库存/预扣排队）。超时扫描任务要有锁或分片避免重复扫描。状态记录会增长需归档。重建扫描全表成本高，应只在低峰或离线执行。

## 10. 面试问题

1. 预扣库存如何防超卖？答：条件更新/行锁/原子扣减。
2. 超时未支付如何释放？答：扫描任务 + 状态机置 EXPIRED。
3. 如何幂等？答：状态机终态 + 条件更新 + 唯一约束。
4. 如何对账/重建？答：从业务事实重算，与增量对比。
5. 释放和确认并发怎么办？答：状态机 CAS / 数据库条件更新保证只有一个成功。

## 11. 验收标准

示例通过；独立练习覆盖状态迁移、幂等、超时释放、重建与不超卖；能画出预扣状态机图。

## 12. 参考资料

- [系统设计：库存预扣与一致性](https://github.com/donnemartin/system-design-primer)
- [MySQL 文档：InnoDB 行锁](https://dev.mysql.com/doc/refman/8.0/en/innodb-locking.html)