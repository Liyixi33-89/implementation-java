# 数据库与缓存 / redis/examples

[返回模块](../../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [RedisStructuresDemo](RedisStructuresDemo.java) | redis-structures | String+TTL、Hash 编码、List、Set、ZSet、Bitmap、HLL、GEO |
| [RedisPersistenceDemo](RedisPersistenceDemo.java) | redis-persistence | fsync 策略、丢失窗口、RDB+AOF 重放、COW、AOF 重写 |
| [RedisCacheDemo](RedisCacheDemo.java) | redis-cache | Cache Aside、穿透/空值、互斥重建、TTL 随机化、本地缓存、逻辑过期 |
| [RedisConsistencyDemo](RedisConsistencyDemo.java) | redis-consistency | 两种顺序的脏窗口、延迟双删、第二次删除失败、TTL 兜底 |
| [RedisHaDemo](RedisHaDemo.java) | redis-ha | 异步复制窗口、哨兵 quorum 选主、脑裂、Cluster slot/hash tag |

示例用内存语义模拟 Redis 行为，**未连接真实 Redis**；真实集成测试见 `eng-it`（planned）。