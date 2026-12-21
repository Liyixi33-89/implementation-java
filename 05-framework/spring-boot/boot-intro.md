---
title: Spring Boot 最小业务闭环
id: boot-intro
category: framework
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["spring-intro", "db-jdbc", "eng-api"]
tags: ["Spring Boot", "API", "Exception"]
estimated_hours: 4
---

# Spring Boot 最小业务闭环

## 1. 学习目标

把订单规则接到 HTTP 与持久层：统一响应体、全局异常映射、参数校验、幂等创建；保证控制器只做协议转换、业务可单测；在未引入真实依赖前不伪称可运行。

## 2. 前置知识

`spring-intro`：[依赖注入与模块边界](../spring/spring-intro.md)；`db-jdbc`：[JDBC 与本地事务](../../04-database/mysql/jdbc/db-jdbc.md)；`eng-api`：[接口契约与输入校验](../../08-engineering/network/eng-api.md)。

## 3. 核心概念

- **分层**：Controller（协议）→ Service（用例/事务）→ Repository（持久化）。
- **统一响应**：`{code, message, data}`，前端按 code 判断。
- **全局异常处理**：`@RestControllerAdvice` + `@ExceptionHandler`；参数错误 400、冲突 409、未知 500 且不泄露堆栈。
- **幂等**：`requestId` 回放原结果，不重复落库。
- **可测性**：Service 不依赖 HTTP，可直接 new 出实例断言。

## 4. 底层原理

Spring Boot 的自动配置通过条件注解装配 Bean；MVC 通过 `DispatcherServlet` 把请求分发给 Controller，参数绑定与校验在进入方法前完成；`@RestControllerAdvice` 捕获异常并映射为响应。业务失败用非受检异常 + 错误码，由全局处理器统一转换为响应，避免每个 Controller 写 try-catch。**未引入 Spring 依赖时，这些注解不会生效**——示例用等价的最小实现演示同一语义。

## 5. 执行流程

HTTP 请求 → Controller 参数绑定/校验 → Service（业务规则/事务/幂等）→ Repository → 返回统一响应；任何异常 → 全局处理器 → 统一错误响应。

## 6. 代码示例

[BootIntroDemo.java](../examples/BootIntroDemo.java)：统一 `ApiResult`、`OrderController` 只做协议转换与异常映射、`OrderService` 校验与幂等、`OrderRepository` 幂等回放、参数错误 400/冲突 409/未知 500 不泄露细节、Service 可脱离 HTTP 直接测试。

```powershell
java 05-framework/examples/BootIntroDemo.java
```

期望 `PASS BootIntroDemo`。示例是最小闭环模拟，**未引入 Spring Boot 依赖**，真实工程需按 `spring-intro` 的容器方式装配。

## 7. 实战练习

1. 把 `OrderService` 用构造器注入组装（见 `spring-intro`）；
2. 为 `create` 写参数校验：requestId 非空、quantity 1..5、SKU 存在；
3. 幂等：同 requestId 返回同一订单且不新增；
4. 全局异常：IllegalArgumentException → 400、IllegalStateException → 409、其它 → 500（不含堆栈）；
5. 断言 Service 可不用 Controller 直接调用测试。

## 8. 常见问题

- Controller 里写业务分支，Service 沦为数据搬运。
- 每个方法 try-catch 返回不同格式，前端无法统一处理。
- 500 响应把异常堆栈/内部信息返回给客户端。
- 用 `@Transactional` 在 Controller 上（事务边界应在 Service）。
- 没引入依赖却宣称"Spring Boot 项目已跑通"。

## 9. 性能与风险

参数校验先于业务执行，尽早失败；幂等记录要有唯一约束；事务尽量短（见 `db-jdbc`）。安全：不信任客户端金额；日志打 TraceId 不打敏感字段；限流与鉴权在入口（见 `eng-security`）。

## 10. 面试问题

1. Controller/Service/Repository 职责？答：协议、用例与事务、持久化。
2. 全局异常处理怎么做？答：`@RestControllerAdvice` + `@ExceptionHandler`。
3. 为什么业务异常不用受检异常？答：统一映射、减少样板。
4. 幂等放在哪一层？答：Service/领域层，Controller 只透传 requestId。
5. 怎么测试 Service？答：不依赖 HTTP，构造器注入可替换依赖。

## 11. 验收标准

示例通过；独立练习覆盖统一响应、异常映射、幂等与 Service 可测；不伪称未引入的依赖已生效。

## 12. 参考资料

- [Spring Boot Reference](https://docs.spring.io/spring-boot/reference/)
- [Spring MVC 异常处理](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-rest-exceptions.html)