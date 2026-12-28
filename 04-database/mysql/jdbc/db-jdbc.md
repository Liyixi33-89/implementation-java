---
title: JDBC 与本地事务
id: db-jdbc
category: database
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["db-sql", "java-exceptions"]
tags: ["JDBC", "Transaction", "PreparedStatement"]
estimated_hours: 3
---

# JDBC 与本地事务

## 1. 学习目标

用 `PreparedStatement` 参数化执行 SQL（防注入）；在同一 `Connection` 上正确开启/提交/回滚事务；用 try-with-resources 关闭连接；理解 `autoCommit` 语义与回滚范围。

## 2. 前置知识

`db-sql`：[SQL 与关系建模](../architecture/db-sql.md)；`java-exceptions`：[异常设计与资源关闭](../../../01-java-core/exceptions/java-exceptions.md)。

## 3. 核心概念

- **`PreparedStatement`**：`?` 占位符 + `setXxx` 绑定；参数不会被当作 SQL 语法。
- **`autoCommit=false`**：手动事务；`commit()` 持久化，`rollback()` 撤销自上次提交以来的改动。
- **同一连接**：事务绑定在 `Connection` 上，跨连接不共享事务。
- **资源关闭**：`try-with-resources` 关闭 `Connection`/`Statement`/`ResultSet`。
- **回滚范围**：同一事务内所有操作一起成功或一起失败。

## 4. 底层原理

JDBC 通过驱动向数据库发送 SQL 与参数。`PreparedStatement` 的**核心价值是参数化防注入**（参数不会被解析为 SQL）。但「解析一次、复用执行计划」**不是所有驱动/数据库都保证**（DB-004）：
- **服务端预编译**：MySQL 需要 `useServerPrepStmts=true`（默认 false 时驱动在客户端做字符串替换后再发普通 SQL）；开启后首次执行 PREPARE，后续 EXECUTE 复用。
- **客户端模拟**：默认模式下驱动把参数安全转义后拼进 SQL 发送，没有服务端 PREPARE，自然也没有「复用执行计划」（执行计划仍由 MySQL 优化器按语句缓存）。
- **其他数据库**：PostgreSQL/Oracle 等通常默认走服务端预编译；MySQL 的 `cachePrepStmts` 是驱动级语句缓存，不等同于服务端 plan cache。
无论哪种模式，参数绑定防注入的结论都成立。事务由数据库连接维护：`setAutoCommit(false)` 后所有语句在同一事务中；未 `commit` 前其他连接看不到（取决于隔离级别）。连接关闭时未提交事务会被回滚（行为依驱动，需显式控制）。

## 5. 执行流程

获取连接 → `setAutoCommit(false)` → 执行多条 `PreparedStatement` → `commit()`；异常 → `rollback()` → 恢复 `autoCommit` → 关闭连接。`try-with-resources` 保证关闭。

## 6. 代码示例

[JdbcDemo.java](../examples/JdbcDemo.java)：参数化插入（注入字符串按字面值存储）、事务提交、事务回滚（第一条也被撤销）、`autoCommit` 模式下 `rollback` 报错、关闭后使用报错、try-with-resources 自动关闭。

```powershell
java 04-database/mysql/examples/JdbcDemo.java
```

期望 `PASS JdbcDemo`。示例用内存实现模拟 JDBC 语义，未连接真实 MySQL。

## 7. 实战练习

实现 `transfer(Connection, ...)`：
1. `setAutoCommit(false)` → 插入两条 → `commit()`；
2. 第二条违反唯一约束时回滚，断言第一条也不存在；
3. 用 `PreparedStatement` 写入 `"x'); DROP TABLE t; --"`，断言它按字面值存储；
4. `autoCommit=true` 时 `rollback` 抛异常；
5. 关闭后调用抛异常；`try-with-resources` 自动关闭。

## 8. 常见问题

- 字符串拼接 SQL → 注入；必须 `PreparedStatement`。
- 用不同连接做事务的两步，回滚不了第一步。
- 忘记 `commit` → 连接关闭时数据丢失。
- 在事务里做远程调用/等 MQ → 长事务、连接池耗尽。
- `finally` 里关闭顺序错（应先 ResultSet → Statement → Connection）。

## 9. 性能与风险

连接池（HikariCP）复用连接，参数 `maximumPoolSize` 要与数据库连接上限匹配；连接泄漏会导致池耗尽。事务要尽量短、避免在事务中做耗时操作；批量操作用 `addBatch/executeBatch`（见 `mybatis-execution`）。隔离级别与锁见 `mysql-mvcc`/`mysql-lock`。

## 10. 面试问题

1. `Statement` 与 `PreparedStatement` 区别？答：参数化防注入（核心）；「复用执行计划」取决于驱动/数据库是否走服务端预编译（MySQL 需 `useServerPrepStmts=true`）。
2. 事务怎么回滚？答：`autoCommit(false)` + `rollback()`，同一连接。
3. 为什么事务要短？答：锁持有、连接占用、并发下降。
4. 连接池耗尽的原因？答：慢 SQL、长事务、泄漏。
5. 隔离级别与脏读？答：见 `mysql-mvcc`。

## 11. 验收标准

示例通过；独立练习覆盖参数化、提交、回滚、关闭；能解释同连接与事务边界。

## 12. 参考资料

- [JDK 21 PreparedStatement](https://docs.oracle.com/en/java/javase/21/docs/api/java.sql/java/sql/PreparedStatement.html)
- [JDK 21 Connection](https://docs.oracle.com/en/java/javase/21/docs/api/java.sql/java/sql/Connection.html)