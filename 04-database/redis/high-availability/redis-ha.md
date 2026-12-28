---
title: 哨兵与 Cluster
id: redis-ha
category: database
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["redis-persistence"]
tags: ["Redis", "Sentinel", "Cluster", "HA"]
estimated_hours: 4
---

# 哨兵与 Cluster

## 1. 学习目标

说清主从复制的异步性与丢失窗口；解释哨兵的主观下线、客观下线（quorum）、选主与故障转移；知道脑裂与数据丢失风险；能说明 Cluster 的 16384 slot、hash tag、MOVED/ASK 与 CROSSSLOT 限制。

## 2. 前置知识

`redis-persistence`：[RDB、AOF 与丢失窗口](../persistence/redis-persistence.md)。

## 3. 核心概念

- **主从复制**：主写从读，异步复制（`repl_backlog` 环形缓冲）；主宕机可能丢失未同步的写。
- **哨兵（Sentinel）**：监控、通知、自动故障转移；主观下线（单哨兵超时）→ 客观下线（达到 `quorum` 个哨兵同意）→ **故障转移领导者选举**（需要**多数派**授权，与 quorum 是**两个不同门槛**）→ 选主（offset 最新优先）→ 通知客户端。
- **脑裂**：网络分区时旧主仍被写入，恢复后应降级为从；需 `min-replicas-to-write` 等配置降低风险。
- **Cluster**：数据分片，16384 slot，`CRC16(key) % 16384`；节点间转发 MOVED/ASK。
- **hash tag**：`{tag}` 让相关 key 落同一 slot。
- **CROSSSLOT**：多 key 操作要求同一 slot，否则报错。

## 4. 底层原理

主从同步分全量（RDB 传输）与增量（基于 offset 的 backlog）。哨兵是独立进程，通过 `INFO`、心跳互相监控。

**两个门槛要分清（REDIS-004）**：
- `quorum`：判定**客观下线**（ODOWN）需要的哨兵同意数（`sentinel.conf` 里 `sentinel monitor <name> <ip> <port> <quorum>` 的最后一个参数）。
- **故障转移领导者选举**：由哨兵投票选出执行故障转移的 leader，需要**多数派授权**（`max(quorum, 多数派)` 的票数），还要满足 `majority` 的条件。
- 二者不是同一个数：例如 5 个哨兵 quorum=2，2 个同意就能判 ODOWN，但选 leader 仍需要 3 票（多数派）；网络分区时只有 2 个哨兵存活就无法选出 leader。

选出 leader 后按 offset 最大的从库提升为主并让其他从库复制新主。Cluster 每个节点负责部分 slot；客户端按 slot 路由，若请求到错节点返回 MOVED（永久）或 ASK（迁移中）。跨 slot 的多 key 操作（`MGET`/事务/Lua）会失败。

## 5. 执行流程

主写 → 异步复制到从 → 主故障 → 哨兵主观下线 → 多哨兵达成客观下线 → 选从为新主 → 其他从复制新主 → 客户端发现新主并切换。Cluster：客户端按 slot → 命中节点直接执行，否则 MOVED/ASK。

## 6. 代码示例

[RedisHaDemo.java](../examples/RedisHaDemo.java)：异步复制窗口、哨兵超时/ quorum 不足不选主、达成 quorum 后选主、路由指向新主、旧主恢复后不路由到它、Cluster slot 与 hash tag 同 slot、CROSSSLOT 演示。

```powershell
java 04-database/redis/examples/RedisHaDemo.java
```

期望 `PASS RedisHaDemo`。

## 7. 实战练习

1. 模拟主写后未复制即宕机，断言从库缺失该数据；
2. 哨兵 quorum=2，只有 1 个哨兵存活时不选主；2 个存活时选主；
3. 选主后断言客户端路由指向新主；
4. 断言 `{u1}` hash tag 的两个 key 落在同一 slot；
5. 说明 Cluster 下 `MGET` 两个不同 slot key 会报什么错。

## 8. 常见问题

- 认为主从同步是强一致——异步复制有丢失窗口。
- 哨兵只有 1 个实例：无法达成 quorum，故障转移不可靠。
- 脑裂：旧主恢复后仍写数据，需降级/配置限制。
- Cluster 下事务/Lua 多 key 跨 slot 报 CROSSSLOT。
- 客户端没配置正确的主从/哨兵地址导致连到旧主。

## 9. 性能与风险

故障转移期间有不可用窗口与数据丢失窗口；Cluster 单热点 slot 仍在单节点。全量同步对大实例有网络与 fork 开销。监控需关注复制延迟、哨兵状态、slot 分布、慢查询。

## 10. 面试问题

1. 主从复制是同步还是异步？答：异步，有丢失窗口。
2. 哨兵如何判定下线？答：主观（单个）→ 客观（quorum）。
3. 哨兵选主依据？答：offset 最新，优先级等。
4. Cluster 的 slot 数与路由？答：16384，CRC16 取模；MOVED/ASK。
5. 什么是 hash tag 与 CROSSSLOT？答：同 slot 技巧 vs 跨 slot 报错。

## 11. 验收标准

示例通过；独立练习覆盖复制窗口、quorum 选主、hash tag；能解释脑裂与 CROSSSLOT。

## 12. 参考资料

- [Redis 文档：高可用](https://redis.io/docs/latest/operate/oss_and_stack/management/replication/)
- [Redis 文档：哨兵](https://redis.io/docs/latest/operate/oss_and_stack/management/sentinel/)
- [Redis 文档：Cluster](https://redis.io/docs/latest/operate/oss_and_stack/management/scaling/)