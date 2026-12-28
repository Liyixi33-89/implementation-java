---
title: RDB、AOF 与丢失窗口
id: redis-persistence
category: database
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["redis-structures"]
tags: ["Redis", "RDB", "AOF", "Persistence"]
estimated_hours: 4
---

# RDB、AOF 与丢失窗口

## 1. 学习目标

说清 RDB 与 AOF 的差异；解释 `appendfsync` 三种策略（always/everysec/no）对应的数据丢失窗口；理解 RDB 的 Copy-On-Write 与 AOF 重写；知道重启时的恢复路径：**开启 AOF 时以 AOF 为恢复源（混合持久化则先加载 AOF 里的 RDB 前缀再重放增量）；只有未开 AOF 才用 RDB**——不能笼统说「先加载 RDB 再重放 AOF」。

## 2. 前置知识

`redis-structures`：[Redis 数据类型与编码](../data-structures/redis-structures.md)。

## 3. 核心概念

- **RDB**：某一时刻的全量快照（二进制文件）；`SAVE` 阻塞主线程，`BGSAVE` fork 子进程后台生成。
- **AOF**：追加写命令日志；重启重放恢复状态。
- **`appendfsync`**：`always`（每条命令 fsync，最慢；**「成功 fsync」也只能降低丢失概率，不能保证绝对不丢**——磁盘/SD 卡写缓存未落盘、硬件故障、文件系统损坏都可能丢）、`everysec`（每秒 fsync，最多丢约 1 秒）、`no`（交给操作系统，丢失窗口更大）。
- **AOF 重写**：压缩冗余命令为最小命令集。
- **混合持久化**：RDB 格式写 AOF 前半段 + 增量命令，兼顾恢复速度与丢失窗口。

## 4. 底层原理

`BGSAVE` 通过 `fork` 子进程，利用写时复制（Copy-On-Write）在子进程读取内存快照；父进程后续写入在页被修改时才复制。AOF 记录的是写命令，`appendfsync` 决定何时调用 fsync 落盘。

**恢复顺序（REDIS-001）**：`appendonly yes` 时 Redis 只用 AOF 文件恢复数据（不会先加载 RDB 再重放 AOF）；若开启混合持久化（`aof-use-rdb-preamble yes`），AOF 文件前半段本身就是 RDB 格式的基线快照，加载顺序 = 先加载这段 RDB 基线 → 再重放其后的增量命令。`appendonly no` 时用 RDB。AOF 重写需要 fork 子进程遍历内存生成新文件，期间新命令写入缓冲区。

## 5. 执行流程

写入 → 追加到 AOF 缓冲区 → 按策略 fsync 到磁盘；RDB 由定时规则或手动触发 BGSAVE。重启：`appendonly yes` → 加载 AOF（混合持久化先读 RDB 前缀再重放增量）；`appendonly no` → 加载 RDB。

## 6. 代码示例

[RedisPersistenceDemo.java](../examples/RedisPersistenceDemo.java)：`always` 策略在模型里不丢（模型假设 fsync 成功即可靠）、`everysec` 刷盘前崩溃丢 3 条、`no` 不主动刷盘、RDB 快照 + AOF 增量重放（含 DEL）、Copy-On-Write 快照不受后续写入影响、AOF 重写压缩 1000 条为 1 条。

```powershell
java 04-database/redis/examples/RedisPersistenceDemo.java
```

期望 `PASS RedisPersistenceDemo`。示例为语义模拟，未连接真实 Redis。

## 7. 实战练习

1. 分别模拟三种 `appendfsync` 策略，断言崩溃时数据是否丢失；
2. 构造 RDB 快照 + 后续 AOF（SET/DEL），重放后断言最终状态；
3. 连续覆盖同一个 key 1000 次，断言重写后只剩 1 条命令；
4. 说明 BGSAVE 的 Copy-On-Write 为什么能在不阻塞写入的同时得到一致快照；
5. 说明重启时 RDB 与 AOF 的加载顺序。

## 8. 常见问题

- 以为 Redis 持久化=数据不丢——异步持久化天然有窗口。
- `SAVE` 阻塞整个 Redis 单线程（生产禁用）。
- AOF 过大需要重写，重写期间有 fork 开销与内存峰值。
- `appendfsync always` 性能下降明显，要权衡；而且「fsync 成功」不等于「数据绝对不丢」（存储设备缓存/硬件故障仍可能丢）。
- 主从切换/故障转移仍可能丢失未同步的数据。

## 9. 性能与风险

`BGSAVE` fork 时写时复制会增加内存使用；AOF 重写期间内存与磁盘 IO 压力大。磁盘写满或 fsync 异常会导致写入失败（依配置）。持久化文件损坏会丢数据，需备份与演练恢复。

## 10. 面试问题

1. RDB 与 AOF 的区别？答：全量快照 vs 命令日志。
2. `appendfsync` 三种策略？答：always/everysec/no。
3. AOF 重写是什么？答：压缩冗余命令。
4. BGSAVE 的写时复制？答：fork 子进程，页修改才复制。
5. Redis 重启恢复顺序？答：优先 AOF（或混合持久化）。

## 11. 验收标准

示例通过；独立练习覆盖丢失窗口、重放、重写；能解释 COW。

## 12. 参考资料

- [Redis 文档：持久化](https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/)
- [Redis 文档：AOF](https://redis.io/docs/latest/operate/oss_and_stack/management/persistence/#append-only-file)