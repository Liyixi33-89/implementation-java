---
title: 连接池调优与优雅停机
id: boot-lifecycle-hikari
category: framework
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["boot-config", "eng-http"]
tags: ["HikariCP", "Connection Pool", "Graceful Shutdown"]
estimated_hours: 4
---

# 连接池调优与优雅停机

## 1. 学习目标

说清连接池的最大连接数、借出等待超时与连接超时的区别（池耗尽 vs 下游慢）；能识别连接泄漏导致池耗尽；掌握优雅停机顺序：摘流 → 等在途请求结束 → 关线程池 → 关连接池；知道 HikariCP 核心参数与超时传导。

## 2. 前置知识

`boot-config`：[自动配置与 Starter](boot-config.md)；`eng-http`：[HTTP 与 REST API](../../08-engineering/network/eng-http.md)。

## 3. 核心概念

- **连接池**：复用物理连接，避免频繁建连；核心指标是活跃连接数、空闲连接数、借用等待时间。
- **池耗尽（借用等待超时）**：所有连接都被借出（或泄漏未归还），新请求在等待队列超时（HikariCP `connectionTimeout`）。
- **连接超时（下游慢/网络不通）**：拿到了连接但建连或查询执行慢，对应 `validationTimeout`/socket timeout/查询超时。
- **连接泄漏**：借出后未在 `finally`/try-with-resources 归还，池最终耗尽；HikariCP `leakDetectionThreshold` 可告警。
- **HikariCP 核心参数**：`maximumPoolSize`（不是越大越好，受 DB 连接上限约束）、`connectionTimeout`、`idleTimeout`、`maxLifetime`（小于 DB `wait_timeout`）、`leakDetectionThreshold`。
- **优雅停机**：先让负载均衡/注册中心摘流（拒新请求）→ 等待在途请求完成 → 关闭 Web 线程池 → 最后关闭连接池；Spring Boot 配 `server.shutdown=graceful` + `spring.lifecycle.timeout-per-shutdown-phase`。
- **超时传导**：上游超时预算 ≥ 本层超时 + 重试总时长，避免上游先超时而下游仍在重试。

## 4. 底层原理

连接池维护空闲队列与借出集合：`borrow()` 先取空闲连接，没有则新建（未达上限），达上限则等待归还或超时。若业务代码借出连接后抛异常却未归还，该连接永久占在借出集合里直到连接失效/泄漏检测告警，池的可用额度随之减少，表现为"数据库连接数没满但应用池耗尽"。HikariCP 在 `maximumPoolSize` 上建议保守（如 CPU 核数 × 2 + 磁盘数），超过数据库 `max_connections` 会造成连接拒绝。`maxLifetime` 需小于数据库空闲超时（如 MySQL `wait_timeout` 默认 8 小时），避免拿到已被服务端关闭的死连接。优雅停机时若直接 `System.exit` 或立刻关连接池，在途请求会失败或数据不一致，所以必须先摘流再等在途归零。

## 5. 执行流程

请求 → 从池借连接（可能等待超时）→ 执行 SQL（可能连接超时/查询超时）→ 归还连接（必须 finally）。停机：`/actuator/shutdown` 或 SIGTERM → 摘流 → 在途请求完成 → 关线程池 → 关连接池。

## 6. 代码示例

[PoolLifecycleDemo.java](../examples/PoolLifecycleDemo.java)：最大连接 2 的借出/归还与复用、第三请求等待超时（池耗尽）、连接泄漏导致池耗尽、正确 finally 归还后复用、优雅停机状态机（摘流拒新 → 在途完成 → STOPPED）、关闭后借用报错。

```powershell
java 05-framework/examples/PoolLifecycleDemo.java
```

期望 `PASS PoolLifecycleDemo`。示例为内存池模型，未连接真实数据库。

## 7. 实战练习

1. 把池 `maximumPoolSize` 改为 4，验证第 5 个并发借用超时；
2. 构造两个并发任务：一个借出后 3 秒才归还、一个立即借出，观察借用等待；
3. 给 `ConnectionPool` 增加借用超时时间统计（模拟等待时间），说明如何区分池耗尽与连接超时；
4. 写出 Spring Boot 优雅停机配置片段（`server.shutdown=graceful`、`spring.lifecycle.timeout-per-shutdown-phase`、Hikari 参数）。

## 8. 常见问题

- **连接池 `maximumPoolSize` 设太大**：打满数据库 `max_connections`，导致其他应用连不上。
- **借连接后异常路径未归还**：池逐渐耗尽，表现为"连接池 wait timeout"。
- **不设 `maxLifetime`**：MySQL 空闲超时后连接被服务端关闭，客户端拿到死连接报错。
- **停机直接杀进程**：在途请求失败、事务未提交。
- **重试预算大于上游超时**：上游已超时返回，下游仍在重试。

## 9. 性能与风险

连接数不是越大越好（上下文切换与 DB 锁竞争）。高并发下连接池应配合限流/背压，避免无限排队。优雅停机等待时间要与 `timeout-per-shutdown-phase` 匹配；关闭连接池前要确保已无在途查询。连接泄漏检测本身有开销，应按需开启。

## 10. 面试问题

1. 连接池耗尽的常见原因？如何排查？
   - 答题要点：连接泄漏（未归还）、慢查询占满、池上限过小；看活跃/等待数、泄漏检测日志、慢 SQL。
2. 借用超时与连接超时的区别？
   - 答题要点：前者拿不到池中连接（池满/泄漏），后者拿到连接但建连或执行慢（下游问题）。
3. HikariCP 关键参数有哪些？`maxLifetime` 为什么要小于数据库 `wait_timeout`？
   - 答题要点：maximumPoolSize、connectionTimeout、idleTimeout、maxLifetime、leakDetectionThreshold；避免拿到服务端已关闭的连接。
4. Spring Boot 优雅停机顺序？
   - 答题要点：摘流 → 等在途请求 → 关 Web 线程池 → 关连接池/其他资源。

## 11. 验收标准

示例 `PoolLifecycleDemo.java` 通过；独立练习覆盖池耗尽、泄漏与优雅停机；能写出 Hikari + graceful shutdown 配置片段。

## 12. 参考资料

- [HikariCP 文档：Configuration](https://github.com/brettwooldridge/HikariCP#configuration-knobs-baby)
- [Spring Boot 文档：Graceful Shutdown](https://docs.spring.io/spring-boot/reference/web/graceful-shutdown.html)
