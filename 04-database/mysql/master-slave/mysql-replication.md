---
title: 复制与读写分离实验
id: mysql-replication
category: database
level: extension
content_status: reviewed
verification: verified
priority: low
prerequisites: ["mysql-mvcc"]
tags: ["MySQL", "Replication", "ReadWriteSplit"]
estimated_hours: 4
---

# 复制与读写分离实验

## 1. 学习目标

说清 MySQL 主从异步复制的三步链路（主库写 binlog → 从库 IO 线程拉取写入 relay log → 从库 SQL 线程回放）；区分“从库已接收（relay）”与“对读可见（applied）”；能针对“刚写入就读不到”的复制延迟窗口设计读主/位点栅栏策略。

## 2. 前置知识

`mysql-mvcc`：[隔离级别与 MVCC](../isolation/mysql-mvcc.md)。

## 3. 核心概念

- **主库 binlog**：记录数据变更事件与提交位点（File/Position 或 GTID）。
- **relay log（中继日志）**：从库 IO 线程拉取主库事件先落本地中继日志，落盘不等于已应用到存储引擎。
- **复制延迟（Replication Lag）**：主库已提交但从库尚未回放的时间差；高并发大事务或从库单线程回放时会放大。
- **读己之写（Read Your Writes）**：写后立即读同一数据时，若从库未追平提交位点则路由回主库，追平后再走从库。
- **半同步复制**：主库提交至少等待一个从库写入 relay log 确认（不要求已回放），减小主宕机丢数据窗口。

## 4. 底层原理

MySQL 8.0 默认异步复制：主库事务提交写入 InnoDB redo log 与 binlog 后即向客户端返回成功；从库 IO 线程异步拉取 binlog 写 relay log，SQL 线程（或并行回放工作线程 `replica_parallel_workers`）顺序/按库或逻辑时钟（WRITESET）回放变更。只有 SQL 线程应用完成并提交后，从库快照才可见该变更。如果此时把读请求直接路由到滞后从库，会出现逻辑上的“写后读失踪”。半同步复制（`rpl_semi_sync_source_enabled`）能确保至少一份副本落盘 relay log，但仍不能消除应用延迟，需要配合路由栅栏、事务内读主或短暂强制读主。

## 5. 执行流程

1. 正常写路径：业务带唯一 `requestId` 在主库提交，获得本次提交位点 `pos`，记录已提交事实。
2. 复制链路：从库 IO 线程拉取事件写 relay log（`received` 推进）；SQL 线程回放后才推进 `applied`。
3. 读路由分支：若读请求要求读到位点 `pos`（写后立即读），检查 `applied >= pos`；未追平则回主库读，追平后可走从库分担读流量。
4. 重放与冲突分支：相同 `requestId` 重复提交直接回放原位点；同键不同变更直接拒绝（冲突），不回滚既有主库数据。

## 6. 代码示例

[ReplicationDemo.java](../examples/ReplicationDemo.java)：演示提交产生位点、IO 接收与 SQL 应用两阶段分离、写后未应用时普通读从库读到旧值、带位点栅栏的读主兜底、应用追平后切回从库读、以及重放与冲突拦截。

```powershell
java 04-database/mysql/examples/ReplicationDemo.java
```

期望输出 `PASS ReplicationDemo: relay lag, read fence, replay and conflict`。示例为单进程模型，未连接真实主从实例。

## 7. 实战练习

1. 修改 `ReplicationDemo`，在连续提交 3 笔订单后只回放 1 笔，断言 `applied < received` 时普通从库读仍为旧值，带所需位点的读请求自动路由主库；
2. 补充 GTID 集合比较思路：把整型位点换成集合包含判断（如 `executed.containsAll(required)`）；
3. 思考：若从库等待追平超时，应降级读主库还是直接报错？分别给出适用业务（下单详情 vs 报表统计）。

## 8. 常见问题

- **误以为半同步就无复制延迟**：半同步只确认写到从库 relay log，SQL 线程回放前依然读不到。
- **盲目全量切主库**：一有延迟就把全部读切回主库，容易在主库打满连接。应仅对“刚写过的实体/用户”短时强制读主或走位点栅栏。
- **大事务导致延迟毛刺**：一次 `DELETE/UPDATE` 十万行在主库写大量行事件，从库回放期间持续阻塞后续事件。

## 9. 性能与风险

读写分离降低主库读压，但引入最终一致窗口；从库数量过多也会增加主库 binlog 发送带宽。大事务、DDL 锁表会急剧拉大从库 lag。若在未验证从库延迟监控的前提下做分库分表或强一致校验，会出现难以复现的偶发脏逻辑。

## 10. 面试问题

1. MySQL 主从复制为什么会有延迟，哪几个阶段可能卡住？
   - 答题要点：主库大事务与高并发写、网络传输与从库 IO 拉取、从库 SQL 线程回放慢（锁等待/无主键/单线程）。
2. 业务写入后立刻查询不到刚写入的记录怎么办？
   - 答题要点：事务内或写后短窗口强制读主、按提交位点（GTID/`MASTER_POS_WAIT`）路由、或关键场景先读缓存/主库。
3. 异步复制、半同步复制和全同步的取舍是什么？
   - 答题要点：吞吐、主宕机 RPO 窗口、延迟与可用性权衡（半同步超时会退化为异步）。

## 11. 验收标准

- 示例 `ReplicationDemo.java` 编译运行通过；
- 能讲清 `received` 与 `applied` 差异及三种写后读路由策略的适用边界；
- 在未实测真实多机主从前，不给出真实吞吐或延迟数字。

## 12. 参考资料

- [MySQL 8.0 Reference Manual: Replication](https://dev.mysql.com/doc/refman/8.0/en/replication.html)
- [MySQL 8.0 Reference Manual: Semisynchronous Replication](https://dev.mysql.com/doc/refman/8.0/en/replication-semisync.html)
