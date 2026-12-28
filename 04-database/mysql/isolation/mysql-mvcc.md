---
title: 隔离级别与 MVCC
id: mysql-mvcc
category: database
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["db-jdbc"]
tags: ["MySQL", "MVCC", "隔离级别", "ReadView"]
estimated_hours: 4
---

# 隔离级别与 MVCC

## 1. 学习目标

说清四种隔离级别与脏读/不可重复读/幻读；用版本链 + ReadView 解释 MVCC 可见性判断；区分快照读与当前读；知道 Undo Log 在回滚与版本链中的作用。

## 2. 前置知识

`db-jdbc`：[JDBC 与本地事务](../jdbc/db-jdbc.md)。

## 3. 核心概念

- **隔离级别**：READ UNCOMMITTED（脏读）、READ COMMITTED（不可重复读）、REPEATABLE READ（InnoDB 默认）、SERIALIZABLE。**RR 下不能简单说「MVCC 解决不可重复读、间隙锁解决幻读」（DB-003）**：要分开看读方式——**快照读**（普通 `SELECT`）由 MVCC ReadView 保证同一事务看到同一版本；**当前读**（`FOR UPDATE`/`LOCK IN SHARE MODE`/`UPDATE`/`DELETE`）读最新已提交版本并加锁，靠间隙锁/临键锁阻止幻读插入。同一个事务里混用快照读与当前读，可能看到「旧快照 + 最新行」并存的错觉。
- **版本链**：每行有隐藏的 `trx_id` 和 `roll_pointer`，指向 Undo Log 中的旧版本。
- **ReadView**：`min_trx_id`、`max_trx_id`、`active_trx_ids`；决定某个版本对当前事务是否可见。
- **快照读**：普通 `SELECT` 读 ReadView 可见的版本；**当前读**：`FOR UPDATE`/`LOCK IN SHARE MODE`/`UPDATE`/`DELETE` 读最新已提交版本并加锁。

## 4. 底层原理

在 RR 下，事务第一次快照读时创建 ReadView，之后一直复用（可重复读）；RC 下每次快照读都新建 ReadView。可见性判断：版本 `trx_id >= max_trx_id` 不可见（视图后才开启的事务）；`trx_id < min_trx_id` 可见；介于两者之间则看是否在 `active_trx_ids` 中（在则不可见）。不可见就沿版本链找更旧的版本。`UPDATE` 基于当前读，并生成新版本写入 Undo。

## 5. 执行流程

事务开始 → 第一次 SELECT 创建 ReadView → 读取行的版本链 → 找第一个可见版本 → 同一事务后续 SELECT 复用该 ReadView（RR）；RC 下每次新建。当前读直接读最新版本并加锁。

## 6. 代码示例

[MvccDemo.java](../examples/MvccDemo.java)：版本链追加、ReadView 可见性（活跃事务/视图创建后事务）、可重复读复用视图、读已提交新建视图、回滚截断未提交版本。

```powershell
java 04-database/mysql/examples/MvccDemo.java
```

期望 `PASS MvccDemo`。示例用内存模型模拟 MVCC 规则，未连接真实 MySQL。

## 7. 实战练习

1. 构造版本链 `v0→v1→v2`，其中 v2 未提交；用 ReadView 断言读不到 v2；
2. 模拟 RR：同一 ReadView 在后续提交后结果不变；
3. 模拟 RC：每次新建 ReadView 能看到最新提交；
4. 模拟回滚：未提交版本被移除；
5. 说明 `UPDATE ... WHERE` 是当前读还是快照读。

## 8. 常见问题

- 把 `SELECT ... FOR UPDATE` 当快照读——它是当前读，会加锁并读最新提交版本。
- 快照读与当前读混用：同一事务里先普通 `SELECT` 拿到快照版本，再 `FOR UPDATE` 读到最新行，两者可能不一致（这是当前读的预期行为，不是 bug）。幻读的防护按读方式分：快照读靠 ReadView，当前读靠间隙锁/临键锁，见 `mysql-lock`。
- 长事务导致 Undo 链过长、旧版本无法清理（`history list length` 增长）。
- 认为 RC 没有 MVCC——RC 每次读新建 ReadView。
- 忘记事务内多次快照读结果一致是 ReadView 复用的结果。

## 9. 性能与风险

长事务使 Undo 膨胀、影响 purge；大事务更新大量行会持锁很久。RC 降低了间隙锁与死锁概率，很多互联网业务选择 RC；RR 是默认值。排查：`SHOW ENGINE INNODB STATUS`、`information_schema.innodb_trx`。

## 10. 面试问题

1. 四种隔离级别分别解决什么问题？答：脏读、不可重复读、幻读。
2. MVCC 的组成部分？答：隐藏列、Undo 版本链、ReadView。
3. ReadView 可见性怎么判断？答：trx_id 与 min/max/active 比较。
4. RR 与 RC 的 MVCC 区别？答：ReadView 复用 vs 每次新建。
5. 快照读与当前读？答：SELECT vs FOR UPDATE/UPDATE。

## 11. 验收标准

示例通过；独立练习能手工推演可见性；能解释 RR/RC 差异与长事务风险。

## 12. 参考资料

- [MySQL 8.0 InnoDB 多版本并发控制](https://dev.mysql.com/doc/refman/8.0/en/innodb-multi-versioning.html)
- [MySQL 8.0 事务隔离级别](https://dev.mysql.com/doc/refman/8.0/en/innodb-transaction-isolation-levels.html)