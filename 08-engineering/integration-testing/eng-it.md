---
title: 真实数据库集成测试
id: eng-it
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["eng-junit", "db-jdbc"]
tags: ["Integration Test", "Testcontainers", "Isolation"]
estimated_hours: 4
---

# 真实数据库集成测试

## 1. 学习目标

说明单元测试与集成测试的边界；用 Testcontainers 生命周期（启动一次共享、结束关闭）验证真实数据库；保证测试间隔离（每次清数据/事务回滚）；知道迁移幂等与失败记录。

## 2. 前置知识

`eng-junit`：[测试用例与 JUnit 思维](../unit-testing/eng-junit.md)；`db-jdbc`：[JDBC 与本地事务](../../04-database/mysql/jdbc/db-jdbc.md)。

## 3. 核心概念

- **单元测试**：无外部依赖、毫秒级、mock 依赖。
- **集成测试**：真实数据库/中间件；验证事务、约束、SQL 与映射。
- **Testcontainers**：用容器提供真实依赖（MySQL/Postgres/Redis）；测试结束销毁。
- **隔离**：每个测试前清表或事务回滚；测试不依赖执行顺序。
- **迁移**：Flyway 脚本在测试库里执行，验证结构与数据一致性。
- **失败处理**：单个测试失败记录并继续，报告不隐藏。
- **H2 的坑**：内存库与 MySQL 语法/隔离级别/锁行为不一致，不能替代真实 MySQL 并发测试。

## 4. 底层原理

Testcontainers 在 JVM 内通过 Docker API 启动容器，`@Container` + `@Testcontainers` 管理生命周期；静态容器类字段可实现"整个测试类共享一次"。测试隔离依赖事务回滚（`@Transactional`）或清表（`TRUNCATE`）。集成测试慢且重，应只覆盖关键路径（事务边界、约束、锁、映射），而不是重复单元测试的细节。

## 5. 执行流程

启动容器（一次）→ 执行迁移建表 → 每个测试：准备数据 → 执行 SUT → 断言 → 清理/回滚 → 所有测试后关闭容器。

## 6. 代码示例

[IntegrationTestDemo.java](../examples/IntegrationTestDemo.java)：容器生命周期（重复启动幂等）、套件测试间隔离、事务回滚（事务内可见/回滚后不可见）、失败被记录且不影响后续测试、迁移幂等。

```powershell
java 08-engineering/examples/IntegrationTestDemo.java
```

期望 `PASS IntegrationTestDemo`。示例是生命周期与隔离语义的模拟，未启动真实容器。

## 7. 实战练习

1. 写一个 `@Container` 的 MySQL/Postgres 测试，验证一条唯一约束；
2. 两个测试方法都插入同一个主键，断言第二个因隔离/回滚互不干扰；
3. 事务回滚测试：方法内插入后断言不可见（或模拟回滚）；
4. 让一个测试抛断言，断言报告记录失败且后续测试仍执行；
5. 说明为什么不能用 H2 替代 MySQL 做锁/隔离级别测试。

## 8. 常见问题

- 测试依赖执行顺序（共享数据未清理）。
- 每个测试都启动容器，速度极慢（应共享/复用）。
- 只测正常路径，不测约束、事务与并发。
- 用 H2 替代 MySQL 测锁行为，结论失真。
- 测试数据不清理残留影响后续用例。

## 9. 性能与风险

集成测试慢，CI 中可单独阶段或 nightly。容器镜像拉取占时间，本地可缓存。并发测试要设超时与退出。数据库容器端口随机分配，避免端口冲突。

## 10. 面试问题

1. 单元测试与集成测试的区别？答：是否依赖外部环境。
2. Testcontainers 解决什么？答：提供真实依赖、环境一致。
3. 如何保证测试隔离？答：清表 / 事务回滚。
4. 为什么不推荐 H2 替代 MySQL 做集成测试？答：语义不一致。
5. 集成测试覆盖哪些点？答：事务、约束、锁、映射。

## 11. 验收标准

示例通过；独立练习能写出容器化集成测试并验证隔离；能说明与单元测试的分工。

## 12. 参考资料

- [Testcontainers 文档](https://java.testcontainers.org/)
- [Flyway 文档](https://documentation.red-gate.com/flyway)