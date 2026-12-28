---
title: Mapper 代理与 SQL 执行
id: mybatis-execution
category: framework
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-proxy", "db-jdbc"]
tags: ["MyBatis", "Mapper", "Cache", "N+1"]
estimated_hours: 4
---

# Mapper 代理与 SQL 执行

## 1. 学习目标

说清 MyBatis 的执行流程（`SqlSessionFactory` → `SqlSession` → `Executor` → `StatementHandler` → `ResultSetHandler`）；解释 Mapper 接口为什么没有实现类也能调用（动态代理）；理解一级缓存的作用域与失效条件；知道 N+1 问题与批量优化。

## 2. 前置知识

`java-proxy`：[JDK 动态代理](../../01-java-core/reflection/java-proxy.md)；`db-jdbc`：[JDBC 与本地事务](../../04-database/mysql/jdbc/db-jdbc.md)。

## 3. 核心概念

- **执行流程**：`SqlSessionFactoryBuilder` → `SqlSessionFactory` → `SqlSession` → `Executor` → `StatementHandler` → `ParameterHandler`/`ResultSetHandler`。
- **Mapper 动态代理**：`MapperProxy` 拦截接口方法，按 `namespace + 方法名` 找到 `MappedStatement` 并执行。
- **一级缓存（本地缓存，MYBATIS-002）**：作用域是 **`SqlSession` 内的 `Executor`**（默认 `BaseExecutor`，每个 `SqlSession` 一个）——不是「一个简单的全局 Map」。**缓存键**由 `MappedStatement` id + 参数边界（参数化 SQL 的 `BoundSql`）+ 分页参数（RowBounds）+ 环境 id 组合决定；同一 `SqlSession` 内相同语句+参数才命中。执行 update/insert/delete、`commit`/`rollback`、关闭或清理时清空。跨 `SqlSession` 不共享（需二级缓存）。
- **二级缓存**：`namespace` 级别，跨 `SqlSession`；默认关闭，需要显式配置（注意脏读与事务提交时机）。
- **N+1（MYBATIS-001）**：先查 N 条主记录，再对每条单独查关联（共 N+1 次）。**MyBatis 没有 `@BatchSize`**——那是 Hibernate 的注解。MyBatis 侧可用：`<collection>`/`<association>` 的嵌套查询（配合 `fetchType="lazy"` 延迟加载）、嵌套结果 `join` 一次查完、`<foreach>` 手写批量 `IN` 查询、`ExecutorType.BATCH` 批量执行、或在 Service 层聚合。判断是否真发生 N+1 要看 `SqlSession`/SQL 日志的实际语句数。
- **批量插入**：`foreach` 拼接或 `ExecutorType.BATCH`；减少网络往返。

## 4. 底层原理

`SqlSession.getMapper(Class)` 用 `MapperProxyFactory` 生成 JDK 代理；调用方法时 `MapperProxy.invoke` 解析 `Method` 为 `MapperMethod`（含 SQL 命令类型与参数映射），通过 `Executor` 执行。`Executor` 负责缓存与事务，`StatementHandler` 负责 JDBC 语句，`ParameterHandler` 设置参数，`ResultSetHandler` 映射结果对象。一级缓存是 `SqlSession` 内的 `Map`（statement + 参数 → 结果）；执行更新会清空缓存避免脏读。

## 5. 执行流程

`getMapper` → 代理拦截 → 找 `MappedStatement` → 查一级缓存 → 未命中则 `Executor.query` → `StatementHandler` 执行 JDBC → `ResultSetHandler` 映射 → 写缓存 → 返回。

## 6. 代码示例

[MybatisDemo.java](../examples/MybatisDemo.java)：Mapper 动态代理（不写实现调用 `findById`/`findByUser`）、一级缓存命中不查库、更新清空缓存后重新查库、不同会话不共享缓存、批量插入减少往返、N+1 查询次数统计。

```powershell
java 05-framework/examples/MybatisDemo.java
```

期望 `PASS MybatisDemo`。示例是语义模拟，未连接真实 MySQL 与 MyBatis 依赖。

## 7. 实战练习

1. 用代理实现 `OrderMapper`，断言不写实现类也能查询；
2. 同一 `SqlSession` 查两次同 id，断言第二次不访问数据库；
3. 执行 `update` 后断言缓存清空、再查能拿到新值；
4. 新建 `SqlSession` 断言重新查库；
5. 构造 N+1 场景，统计查询次数并给出消除方案；100 条批量插入断言往返次数远小于 100。

## 8. 常见问题

- 在 `foreach` 中写 `#{}` 而非 `${}` 防止注入；`${}` 只用于列名/表名等不可参数化位置。
- 一级缓存只在同一 `SqlSession` 内生效；Spring 下每次调用可能不同 `Session`（取决于事务）。
- 二级缓存跨 namespace 共享与事务提交顺序可能脏读，需谨慎开启。
- 循环里单条查询产生 N+1；用关联查询或批量查询。
- 批量插入逐条执行导致往返次数爆炸（用 `ExecutorType.BATCH` 或 `foreach`）。

## 9. 性能与风险

一级缓存默认开启且只在 session 内，命中率有限，不要依赖它做业务缓存。大 `foreach` 批量可能超 SQL 长度限制，需分批。二级缓存在写多读少或跨表时容易脏。`select *` 与 `ResultSetHandler` 映射大量列成本高。

## 10. 面试问题

1. Mapper 接口为什么没有实现类也能用？答：JDK 动态代理 + MappedStatement。
2. MyBatis 执行流程？答：SqlSessionFactory → SqlSession → Executor → StatementHandler → ResultSetHandler。
3. 一级缓存作用域与失效条件？答：**`SqlSession` 内的 `Executor` 级本地缓存**（缓存键 = MappedStatement id + 参数 + RowBounds + 环境）；更新/提交/回滚/关闭清空。
4. 二级缓存的问题？答：跨 namespace 脏读、需要事务提交后才生效。
5. 如何解决 N+1？答：嵌套结果 `join` 一次查完 / `<foreach>` 批量 `IN` / 嵌套查询 + 延迟加载 / `ExecutorType.BATCH`；**`@BatchSize` 是 Hibernate 的注解，不是 MyBatis 的**。

## 11. 验收标准

示例通过；独立练习覆盖代理调用、缓存命中/失效、批量与 N+1；能画出执行流程。

## 12. 参考资料

- [MyBatis 文档：Mapper](https://mybatis.org/mybatis-3/sqlmap-xml.html)
- [MyBatis 文档：缓存](https://mybatis.org/mybatis-3/sqlmap-xml.html#cache)