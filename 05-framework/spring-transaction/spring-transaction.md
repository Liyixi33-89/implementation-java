---
title: 事务传播与失效排查
id: spring-transaction
category: framework
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["spring-aop", "db-jdbc"]
tags: ["Spring", "Transaction", "Propagation"]
estimated_hours: 4
---

# 事务传播与失效排查

## 1. 学习目标

说清七种事务传播行为；用"异常 + 回滚"验证 `REQUIRED`、`REQUIRES_NEW`、`NESTED` 的差异；列出 `@Transactional` 失效的常见场景并解释原因；知道事务边界应在 Service 层。

## 2. 前置知识

`spring-aop`：[代理边界与切面](../spring-aop/spring-aop.md)；`db-jdbc`：[JDBC 与本地事务](../../04-database/mysql/jdbc/db-jdbc.md)。

## 3. 核心概念

- **传播行为**：`REQUIRED`（默认，加入或新建）、`REQUIRES_NEW`（总是新建）、`NESTED`（**保存点嵌套，依赖底层数据库对 savepoint 的支持**，例如 MySQL InnoDB 支持；不支持 savepoint 的数据源/事务管理器上会失败）、`SUPPORTS`、`NOT_SUPPORTED`、`MANDATORY`、`NEVER`。
- **回滚规则**：默认只在遇到 `RuntimeException`/`Error` 时回滚；受检异常需 `rollbackFor`。
- **代理边界**：同类调用不走代理 → 事务失效。
- **只读**：`@Transactional(readOnly=true)` 是提示，不是强制。
- **事务管理器**：多数据源需指定 `transactionManager`。

## 4. 底层原理

`@Transactional` 由 `TransactionInterceptor`（AOP 通知）实现：方法前开启事务（传播行为决定加入/新建），方法正常返回提交，异常按 `rollbackFor` 判定回滚。`REQUIRES_NEW` 会挂起外层事务并开新事务，因此内层提交不受外层回滚影响；`NESTED` 使用保存点，内层回滚只回到保存点。事务与连接绑定在 `Connection` 上，同一事务必须在同一连接。

## 5. 执行流程

调用 Service 方法 → 拦截器开启事务（传播决定）→ 执行业务（同一连接）→ 正常提交 / 异常回滚 → 返回。同类内部调用：直接执行目标方法，不经过拦截器。

## 6. 代码示例

[SpringTransactionDemo.java](../examples/SpringTransactionDemo.java)：`REQUIRED` 回滚（内外一起）、`REQUIRES_NEW` 内层独立提交、`NESTED` 保存点回滚、`SUPPORTS/MANDATORY/NEVER` 边界、同类内部调用无事务、失效场景清单。

```powershell
java 05-framework/examples/SpringTransactionDemo.java
```

期望 `PASS SpringTransactionDemo`。

## 7. 实战练习

1. `REQUIRED`：外层抛异常，内层写入也回滚；
2. `REQUIRES_NEW`：内层提交后外层失败，内层仍保留；
3. `NESTED`：内层回滚不影响外层提交；
4. `MANDATORY` 无事务时抛异常；`NEVER` 在事务中抛异常；
5. 写出同类内部调用导致事务失效的复现步骤与修复方式。

## 8. 常见问题

- **同类内部调用**（`this.method()`）不走代理 → 事务失效。
- **异常被 catch 吞掉** → 拦截器看不到异常，不回滚。
- 抛出受检异常未配 `rollbackFor` → 不回滚。
- 方法非 public（CGLIB 代理规则）→ 失效。
- 在事务里做远程调用/等 MQ → 长事务、连接池耗尽。

## 9. 性能与风险

事务尽量短：不要在事务内做 IO、远程调用、发消息。`REQUIRES_NEW` 会占用额外连接，并发高时可能耗尽连接池。`NESTED` 依赖数据库保存点支持。大事务导致锁持有久、Undo 堆积。

## 10. 面试问题

1. 七种传播行为？答：REQUIRED/REQUIRES_NEW/NESTED/SUPPORTS/NOT_SUPPORTED/MANDATORY/NEVER。
2. `REQUIRES_NEW` 与 `NESTED` 的区别？答：独立事务 vs 保存点。
3. 事务失效的常见原因？答：自调用、非 public、吞异常、受检异常、多数据源。
4. 为什么异常必须抛出才回滚？答：拦截器靠异常判定。
5. 事务应该放在哪一层？答：Service 层。

## 11. 验收标准

示例通过；独立练习覆盖三种传播行为、失效场景；能解释代理边界与回滚规则。

## 12. 参考资料

- [Spring 文档：事务管理](https://docs.spring.io/spring-framework/reference/data-access/transaction.html)
- [Spring 文档：事务传播](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html)