---
title: Redis 锁、租约与 fencing
id: dist-lock
category: distributed-system
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["redis-structures", "concurrency-aqs"]
tags: ["Distributed Lock", "Redis", "Fencing"]
estimated_hours: 4
---

# Redis 锁、租约与 fencing

## 1. 学习目标

用 `SET NX PX` + owner token 实现可释放的分布式锁；理解租约过期导致的并发问题，以及 `fencing token` 如何让下游拒绝过期持有者的写入；说清单实例/主从/Redlock 的边界，知道什么场景需要用数据库/ZK 或 fencing。

## 2. 前置知识

`redis-structures`：[Redis 数据类型与编码](../../04-database/redis/data-structures/redis-structures.md)；`concurrency-aqs`：[AQS 与 ReentrantLock](../../03-concurrency/locks/concurrency-aqs.md)。

## 3. 核心概念

- **加锁**：`SET key token NX PX ttl` 原子，`token` 必须是唯一 owner（UUID）。
- **释放**：Lua `if get(key)==token then del(key)`，避免误删别人的锁。
- **续期（看门狗）**：业务未完成前周期续期；续期同样要校验 token。
- **租约过期**：持有者可能仍未完成，锁被他人拿到 → 两个执行者并发。
- **fencing token**：每次获得锁递增一个 token 传给下游；下游只接受更大的 token，拒绝旧持有者的迟到写入。
- **Redlock**：向多个独立 Redis 节点加锁，多数成功才算成功；仍受时钟漂移/网络分区影响，有争议。
- **不可用于**：需要强一致、不能容忍"锁丢失"的场景（如金融扣款）；改用数据库唯一约束/乐观锁/事务。
- **锁与业务**：锁只防并发，业务正确性仍需唯一约束/条件更新兜底。

## 4. 底层原理

Redis 单实例用 `SET NX` 做互斥；主从异步复制意味着主宕机时锁可能未同步到从库，新主没有锁 → 两个客户端同时持有。TTL 防止持有者崩溃后锁永久存在，但业务执行超过 TTL 时锁失效。fencing token 由锁服务单调递增提供，下游存储记录最大 token 并拒绝更小 token 的写入，从而在"锁已过期但旧持有者仍写"时保护数据。Redis 自身不提供严格单调的 fencing token（INCR 在故障切换时可能回退），生产常用数据库行/单调序列。

## 5. 执行流程

`SET key token NX PX ttl` → 成功执行业务（携带 fencing token）→ 业务期间续期 → 完成释放（Lua 校验 token）。若超时未完成：锁过期 → 新持有者获得锁并拿到更大 token → 旧持有者迟到写入被下游拒绝。

## 6. 代码示例

[DistributedLockDemo.java](../examples/DistributedLockDemo.java)：互斥（A 拿到 B 拿不到）、错误 token 不能释放、过期后 B 可获取、续期延长过期时间、旧持有者迟到写入被 fencing token 拒绝、误删防护（A 释放不删 B 的锁）、Redlock 风险清单。

```powershell
java 07-distributed-system/examples/DistributedLockDemo.java
```

期望 `PASS DistributedLockDemo`。

## 7. 实战练习

1. A 加锁成功后 B 尝试加锁应失败；
2. 用错误 token 释放应失败；A 用自己 token 释放成功；
3. 锁过期后 B 可加锁；
4. 续期后过期时间延长，按新时间释放成功；
5. 旧持有者迟到写入被 fencing token 拒绝，数据保持新持有者的值。

## 8. 常见问题

- 释放时不校验 token → 误删他人锁。
- 不设 TTL → 持有者崩溃锁永久存在。
- 业务执行超过 TTL 且不续期 → 并发执行。
- 用 `SETNX` + 单独 `EXPIRE` 非原子 → 中间崩溃无过期时间。
- 把 Redis 锁当作强一致保证（主从切换会丢锁）。
- 锁只保证并发安全，业务唯一约束仍需数据库兜底。

## 9. 性能与风险

锁粒度过粗导致吞吐低；热点 key 争抢严重。续期线程需要单独管理（看门狗）。fencing token 必须是单调的（Redis INCR 在故障切换可能回退）。Redlock 增加延迟与节点依赖，收益有争议。锁超时时间要覆盖业务 P99 并留余量。

## 10. 面试问题

1. Redis 锁怎么实现？答：SET NX PX + 唯一 token + Lua 释放。
2. 为什么释放要校验 token？答：防止误删他人锁。
3. 锁过期了怎么办？答：fencing token 让下游拒绝旧持有者。
4. Redis 锁安全吗？答：单实例/主从切换会丢锁，Redlock 有争议。
5. 什么时候不用 Redis 锁？答：强一致场景用 DB/事务或 ZK。

## 11. 验收标准

示例通过；独立练习覆盖互斥、token 释放、过期、续期与 fencing；能解释 Redlock 的边界。

## 12. 参考资料

- [Redis 文档：分布式锁](https://redis.io/docs/latest/develop/use/patterns/distributed-locks/)
- [Martin Kleppmann：How to do distributed locking](https://martin.kleppmann.com/2016/02/08/how-to-do-distributed-locking.html)