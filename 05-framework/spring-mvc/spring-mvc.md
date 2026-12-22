---
title: 请求处理链
id: spring-mvc
category: framework
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["boot-intro"]
tags: ["Spring MVC", "Filter", "Interceptor"]
estimated_hours: 4
---

# 请求处理链

## 1. 学习目标

说清 `DispatcherServlet` 的请求处理流程（HandlerMapping → 拦截器 → HandlerAdapter → 视图/响应）；区分 Filter 与 HandlerInterceptor 的位置与职责；能解释 `preHandle` 返回 false 的短路行为与 `@ExceptionHandler` 的作用范围。

## 2. 前置知识

`boot-intro`：[Spring Boot 最小业务闭环](../spring-boot/boot-intro.md)。

## 3. 核心概念

- **DispatcherServlet**：前端控制器，分发请求到 handler。
- **流程**：请求 → Filter 链 → DispatcherServlet → HandlerMapping（找 handler）→ HandlerInterceptor.preHandle → HandlerAdapter 调用 Controller → 返回值处理（`@ResponseBody` 序列化）→ postHandle → 渲染 → afterCompletion → 返回。
- **Filter**：Servlet 规范层，包裹整个请求；可改请求/响应。
- **HandlerInterceptor**：Spring MVC 层，只对已匹配的 handler 生效。
- **短路**：`preHandle` 返回 false → 不再调用 handler，`postHandle` 不执行，`afterCompletion` 仍会执行。
- **`@ExceptionHandler`/`@ControllerAdvice`**：处理 handler 抛出的异常。

## 4. 底层原理

`DispatcherServlet.doDispatch` 依次调用 `getHandler`（返回 handler + 拦截器链）、`getHandlerAdapter`、`applyPreHandle`（任一返回 false 则停止并调用已执行拦截器的 `afterCompletion`）、`ha.handle`（调用 Controller 方法）、`applyPostHandle`、视图渲染、`triggerAfterCompletion`。`@ControllerAdvice` 的异常处理器在 `processHandlerException` 阶段被调用，找不到则抛给容器（500）。

## 5. 执行流程

请求 → Filter → DispatcherServlet → 找 handler（404 若没有）→ preHandle（false 则短路）→ Controller → postHandle → afterCompletion。异常：catch 后交给 `@ExceptionHandler`，没有则 500。

## 6. 代码示例

[SpringMvcDemo.java](../examples/SpringMvcDemo.java)：迷你 DispatcherServlet、拦截器 pre/post/afterCompletion 顺序、缺身份 403 短路、未知路径 404 不进拦截器、handler 抛异常走全局处理返回 500、参数非法 400。

```powershell
java 05-framework/examples/SpringMvcDemo.java
```

期望 `PASS SpringMvcDemo`。

## 7. 实战练习

1. 写一个拦截器记录 pre/post/afterCompletion，断言正常请求的顺序；
2. `preHandle` 返回 false，断言返回 403 且 `postHandle` 不执行；
3. 未知路径返回 404 且不触发拦截器；
4. handler 抛异常，断言 `afterCompletion` 收到异常且全局处理返回 500（不泄露堆栈）；
5. 说明 Filter 与 HandlerInterceptor 的区别（位置、能否修改请求、是否只对 handler 生效）。

## 8. 常见问题

- `preHandle` 返回 false 后 `afterCompletion` 仍会执行（已执行过的拦截器）。
- Filter 里抛异常不会被 `@ControllerAdvice` 捕获（它在 MVC 之外）。
- 拦截器里改了请求体流导致后续读不到（流只能读一次）。
- 404 不会触发拦截器（没有 handler）。
- `@ResponseBody` 返回值序列化失败会变成 500，需统一异常处理。

## 9. 性能与风险

拦截器做鉴权/日志时要注意顺序（`@Order`）与短路；Filter 里的耗时操作影响所有请求。请求体大小与超时需限制。异常处理不能返回内部堆栈与 SQL。

## 10. 面试问题

1. DispatcherServlet 的工作流程？答：HandlerMapping → preHandle → HandlerAdapter → postHandle → 渲染 → afterCompletion。
2. Filter 与 HandlerInterceptor 的区别？答：Servlet 层 vs Spring MVC 层。
3. `preHandle` 返回 false 会怎样？答：短路，不调 handler。
4. `@ControllerAdvice` 做什么？答：全局异常处理。
5. 404 会进拦截器吗？答：不会。

## 11. 验收标准

示例通过；独立练习覆盖顺序、短路、404、异常；能画出完整请求链。

## 12. 参考资料

- [Spring 文档：DispatcherServlet](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-servlet.html)
- [Spring 文档：拦截器](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-config/interceptors.html)