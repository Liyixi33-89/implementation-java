---
title: 行锁、死锁与条件更新
id: mysql-lock
category: database
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["mysql-mvcc"]
tags: ["MySQL", "Lock", "Deadlock"]
estimated_hours: 4
---

# 行锁、死锁与条件更新

## 1. 学习目标

说清 InnoDB 的行锁类型（记录锁、间隙锁、临键锁）与加锁规则；能通过等待图判断死锁；用条件更新替代"先查后改"避免超卖；掌握死锁排查（`SHOW ENGINE INNODB STATUS`）与业务规避。

## 2. 前置知识

`mysql-mvcc`：[隔离级别与 MVCC](../isolation/mysql-mvcc.md)。

## 3. 核心概念

- **记录锁（Record Lock）**：锁住索引记录本身。
- **间隙锁（Gap Lock）**：锁住索引记录之间的间隙，阻止插入；间隙锁之间可共存。
- **临键锁（Next-Key Lock）**：记录锁 + 前面的间隙；**是 RR 隔离级别下 InnoDB 的典型加锁形式，但具体加什么锁取决于索引、查询条件（唯一等值 vs 范围）、是否命中记录及优化器选择的执行计划**，不能概括为「RR 下默认一律临键锁」。
- **共享锁 S / 排他锁 X**：S 可共享，X 互斥。
- **条件更新**：`UPDATE ... WHERE available >= ?`，用影响行数判定成功。
- **死锁**：两个事务互相等待对方持有的锁；InnoDB 检测到后回滚代价较小的事务。

## 4. 底层原理

InnoDB 锁加在索引记录上（没有索引则退化为扫描并锁很多行）。RR 下 `SELECT ... FOR UPDATE` 的加锁范围**不是一条固定规则**，要看索引、查询条件、是否命中记录和执行计划：唯一索引等值命中且记录存在 → 通常是记录锁；唯一索引等值未命中 → 间隙锁；范围查询 → 临键锁/间隙锁；未用索引或全表扫描 → 锁大量记录（甚至全部）。间隙锁防止幻读（阻止其他事务在区间内插入）。死锁检测维护等待图，发现环后选择回滚其中一个事务；`innodb_lock_wait_timeout` 控制等待超时。验证手段：`performance_schema.data_locks` / `SHOW ENGINE INNODB STATUS`，不要只背「RR 默认 Next-Key Lock」。

## 5. 执行流程

事务 A 加锁 → 事务 B 请求同一行冲突 → B 等待 → A 释放后 B 继续；若 A 又等待 B 持有的锁 → 形成环 → InnoDB 回滚一个。条件更新：`UPDATE` 原子判断并修改，`affected rows = 1` 表示成功，`0` 表示库存不足。

## 6. 代码示例

[MysqlLockDemo.java](../examples/MysqlLockDemo.java)：S/X 行锁冲突与等待记录、间隙锁共存、等待环检测死锁、无环不误判、条件更新 100 次尝试恰好成功 10 次、先查后改竞态反例。

```powershell
java 04-database/mysql/examples/MysqlLockDemo.java
```

期望 `PASS MysqlLockDemo`。示例为内存模拟，未连接真实 MySQL。

## 7. 实战练习

1. 两个事务对同一行加 S 锁可共存；第三个事务加 X 锁应等待；
2. 构造 A 等 B、B 等 A 的等待环，断言检测到死锁；
3. 单向等待（C 等 B，B 不等待）不应判为死锁；
4. 用条件更新让 100 次扣减恰好成功 10 次、库存归零；
5. 复现"先查后改"竞态：两次查询之间被其他事务扣空，检查通过但实际不足。

## 8. 常见问题

- 先查后改：检查与更新之间有窗口，并发下超卖。
- 没有索引的查询会锁扫描的所有行（甚至全表）。
- 间隙锁之间可共存但会阻塞插入，容易死锁。
- 长事务持锁久，导致锁等待与超时。
- 死锁不一定能完全避免，要用重试 + 稳定加锁顺序降低概率。

## 9. 性能与风险

锁等待会阻塞连接池；高并发热点行更新（库存）要短事务、按固定顺序加锁、失败重试。`SELECT ... FOR UPDATE` 只在需要当前读时用，避免扩大锁范围。死锁日志能给出冲突 SQL 与事务信息。

## 10. 面试问题

1. 行锁、间隙锁、临键锁的区别？答：记录、间隙、记录+间隙。
2. 什么是死锁？如何排查？答：互相等待；`SHOW ENGINE INNODB STATUS` 看 LATEST DETECTED DEADLOCK。
3. 为什么条件更新能防超卖？答：一条 SQL 原子判断并修改。
4. 为什么"先查后改"不安全？答：检查与更新间有竞态窗口。
5. 间隙锁什么时候会加？答：RR 下范围查询/当前读。

## 11. 验收标准

示例通过；独立练习覆盖锁冲突、死锁环、条件更新与竞态反例；能解释为何 `locked >= qty` 不能替代业务归属校验。

## 12. 参考资料

- [MySQL 8.0 InnoDB 锁](https://dev.mysql.com/doc/refman/8.0/en/innodb-locking.html)
- [MySQL 8.0 死锁](https://dev.mysql.com/doc/refman/8.0/en/innodb-deadlocks.html)