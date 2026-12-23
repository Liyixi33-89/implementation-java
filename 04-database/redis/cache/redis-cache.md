---
title: Cache Aside 与缓存故障
id: redis-cache
category: database
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["redis-structures"]
tags: ["Redis", "Cache", "穿透/击穿/雪崩"]
estimated_hours: 4
---

# Cache Aside 与缓存故障

## 1. 学习目标

实现 Cache Aside 读路径；说清缓存穿透、击穿、雪崩的成因与防护（空值缓存、互斥重建、TTL 随机化）；知道本地缓存与逻辑过期（stale-while-revalidate）的适用场景。

## 2. 前置知识

`redis-structures`：[Redis 数据类型与编码](../data-structures/redis-structures.md)。

## 3. 核心概念

- **Cache Aside**：读：先读缓存，未命中读库并回填；写：更新库后删除缓存（见 `redis-consistency`）。
- **缓存穿透**：查询不存在的数据，每次都打库；防护：空值缓存（短 TTL）、布隆过滤器、参数校验。
- **缓存击穿**：热点 key 过期瞬间大量并发回源；防护：互斥重建（`SET NX` 或本地锁）、逻辑过期。
- **缓存雪崩**：大量 key 同时过期或 Redis 故障，流量打到库；防护：TTL 随机化、多级缓存、熔断降级、高可用。
- **本地缓存**：Caffeine/`ConcurrentHashMap`，极短 TTL，减少热点 key 访问 Redis。
- **逻辑过期**：不设 Redis TTL，数据里带过期时间，过期后返回旧值并异步重建。

## 4. 底层原理

缓存未命中（cache miss）时回源数据库，若并发极高且 key 刚过期，所有请求同时回源（击穿）。空值缓存的 TTL 要短，避免长期占用内存与掩盖数据恢复。互斥重建用一把锁保证只有一个线程回源，其余等待后读缓存。TTL 随机化把过期时间打散，降低同时失效概率。

## 5. 执行流程

读：`GET key` → 命中返回 → 未命中 → 加锁/空值判断 → 读库 → 回填（空值写标记）→ 返回。过期：逻辑过期方案读到过期值 → 返回旧值 + 触发后台重建。

## 6. 代码示例

[RedisCacheDemo.java](../examples/RedisCacheDemo.java)：Cache Aside 首次回源/命中、穿透与空值缓存（短 TTL 到期后重新回源）、热点击穿 16 线程互斥重建只回源一次、TTL 随机化分散度、本地缓存减少 Redis 访问、逻辑过期先返旧值再重建。

```powershell
java 04-database/redis/examples/RedisCacheDemo.java
```

期望 `PASS RedisCacheDemo`。示例在同一条目内保存值和 TTL，原子检查并删除当前过期条目，避免迟到的过期清理误删新回填。它只验证进程内模型的断言，不验证 Redis 节点的并发语义、分布式互斥或真实回源超时。

## 7. 实战练习

1. 实现 Cache Aside 读并断言命中时不访问数据库；
2. 不存在的 key 连续读 5 次，断言每次都打库；加空值缓存后再读，断言第二次不打库；
3. 16 线程并发读过期的热点 key，断言只回源一次且都拿到新值；
4. 生成 100 个随机 TTL，断言分散度足够；
5. 实现逻辑过期：过期时先返回旧值并触发重建。

## 8. 常见问题

- 空值缓存 TTL 过长，数据恢复后仍返回空。
- 互斥重建锁粒度过大（全局一把锁）导致其他 key 被阻塞。
- TTL 全设同一值 → 同一时刻集中过期。
- 只做一层缓存：Redis 故障即打穿数据库。
- 逻辑过期方案读到旧值需业务能接受短暂不一致。

## 9. 性能与风险

缓存命中率不是越高越好，要看回源流量分布；热点 key 会打满单分片。空值缓存占用内存，需短 TTL 与容量限制。互斥重建的等待时间要设超时。熔断降级在缓存不可用时保护数据库。

## 10. 面试问题

1. 缓存穿透/击穿/雪崩的区别？答：不存在的数据、热点过期、大量同时失效。
2. 各自防护方案？答：空值缓存/布隆、互斥重建/逻辑过期、TTL 随机化/高可用。
3. Cache Aside 的写路径？答：更新库后删除缓存。
4. 逻辑过期的优缺点？答：不阻塞读但可能返回旧值，需异步重建。
5. 为什么空值缓存要短 TTL？答：避免长期返回空。

## 11. 验收标准

示例通过；独立练习覆盖三种故障防护、互斥重建与逻辑过期；能按场景选方案。

## 12. 参考资料

- [Redis 文档：缓存](https://redis.io/docs/latest/develop/use/patterns/)
- [Redis 文档：客户端缓存模式](https://redis.io/docs/latest/develop/use/client-side/)