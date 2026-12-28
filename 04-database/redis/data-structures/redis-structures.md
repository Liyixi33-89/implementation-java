---
title: Redis 数据类型与编码
id: redis-structures
category: database
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-map"]
tags: ["Redis", "Data Structures", "TTL"]
estimated_hours: 4
---

# Redis 数据类型与编码

## 1. 学习目标

按场景选对 Redis 数据结构（String/Hash/List/Set/ZSet/Bitmap/HyperLogLog/GEO）；说清过期删除（惰性 + 定期抽样）；知道小集合的紧凑编码与大集合的转换阈值；能实现签到、排行榜、UV、附近的人等常见需求。

## 2. 前置知识

`java-map`：[Map、Set 与业务去重](../../../01-java-core/collections/java-map.md)。

## 3. 核心概念

- **String**：缓存、计数器（`INCR`）、分布式锁（`SET NX PX`）；值最大 512MB。
- **Hash**：对象存储，字段级更新；字段数少时用 listpack，超过阈值转 hashtable。
- **List**：左右插入的队列/栈；底层 quicklist。
- **Set**：去重、交集/并集。
- **ZSet**：按 score 排序，同分按成员字典序；小集合 listpack，大集合 skiplist + dict。
- **Bitmap**：位操作，签到/状态位。
- **HyperLogLog**：UV 近似统计，误差约 0.81%。**「12KB」是稠密表示（dense，寄存器 16384 个、每 6 bit）的典型空间占用**：基数很小时 Redis 用稀疏表示（sparse）可小很多，只有稀疏超过阈值（`hll-sparse-max-bytes`，默认 3000）才转稠密。所以说「固定 12KB」不准确，应是「稠密表示约 12KB」。
- **GEO**：底层是 ZSet，按距离查询附近。
- **过期删除**：惰性删除（访问时检查）+ 定期抽样删除；不会在到期瞬间全部删除。

## 4. 底层原理

Redis 用 `redisObject` 包装 value，`type` 为数据类型、`encoding` 为底层结构。编码可在运行时升级（如 Hash 字段超过 512 或单项超长转 hashtable），不可逆降级。TTL 存在过期字典，访问时惰性检查 + 后台周期性抽样 `activeExpireCycle`。HyperLogLog 用概率计数（14 位桶 + 6 位寄存器）估计基数，不存储原始元素。GEO 把经纬度编码进 ZSet 的 score。

## 5. 执行流程

`SETEX key ttl` → 写入 value 与过期时间 → 到期后访问时发现过期并删除（惰性）；即使没有访问，后台定期抽样清理。`INCR`/`ZADD`/`PFADD` 等命令各自更新对应结构。

## 6. 代码示例

[RedisStructuresDemo.java](../examples/RedisStructuresDemo.java)：String + TTL 惰性删除与定期抽样、`INCR`、Hash 字段更新与编码阈值、List 两侧插入、Set 交集、ZSet 同分字典序与排名、Bitmap 签到、HyperLogLog 基数估计、GEO 附近查询。

```powershell
java 04-database/redis/examples/RedisStructuresDemo.java
```

期望 `PASS RedisStructuresDemo`。示例是内存语义模拟，未连接真实 Redis。

## 7. 实战练习

1. `SETEX` 后断言到期读取返回 null（惰性删除）；抽样清理后再断言；
2. Hash 写入 512 个字段后断言转为 hashtable；
3. ZSet 给三个成员相同 score，断言按字典序排序；
4. Bitmap 设置 4 位后断言 `bitcount`；
5. 用 HyperLogLog 统计 1 万个用户，断言估计误差在合理范围。

## 8. 常见问题

- 以为过期是"到期立刻删除"——实际惰性 + 抽样，内存可能延迟释放。
- 大集合用 `HGETALL`/`KEYS` 阻塞 Redis 单线程。
- 需要顺序时用 ZSet 而不是 List（List 只能头尾操作）。
- Bitmap 位偏移要预估（按用户 ID 直接做偏移可能非常大）。
- HyperLogLog 不能删除元素，也不返回精确值。

## 9. 性能与风险

`KEYS`/`FLUSHALL`/大 key 操作会阻塞单线程。大 key 拆分或压缩；热点 key 分片。ZSet 的 `ZRANGE` 大范围返回耗网络。过期键多时抽样会带来 CPU 开销。内存淘汰策略见 `redis-ha`。

## 10. 面试问题

1. Redis 五种基础数据类型及用途？答：String/Hash/List/Set/ZSet。
2. ZSet 底层结构？答：小集合 listpack，大集合 skiplist + dict。
3. 过期键如何删除？答：惰性 + 定期抽样。
4. HyperLogLog 原理与误差？答：概率估计，约 0.81%；稠密表示约 12KB（小基数用稀疏表示更省）。
5. GEO 底层是什么？答：ZSet（geohash 作为 score）。

## 11. 验收标准

示例通过；独立练习覆盖 TTL、编码阈值、ZSet 排序、Bitmap、HLL 误差；能按场景选型。

## 12. 参考资料

- [Redis 文档：数据类型](https://redis.io/docs/latest/develop/data-types/)
- [Redis 文档：键过期](https://redis.io/docs/latest/commands/expire/)