---
title: 代理边界与切面
id: spring-aop
category: framework
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-proxy", "spring-bean"]
tags: ["Spring", "AOP", "Proxy"]
estimated_hours: 4
---

# 代理边界与切面

## 1. 学习目标

用 AOP 写通知（Before/AfterReturning/AfterThrowing/Around）；说清代理边界（同类内部调用不走代理；JDK 代理只拦接口 public 方法，CGLIB/Spring 6 类代理可拦 protected/包级方法，private/static/final 不生效）；理解 JDK 代理与 CGLIB 的选择；能解释"为什么事务/日志在自调用时失效"。

## 2. 前置知识

`java-proxy`：[JDK 动态代理](../../01-java-core/reflection/java-proxy.md)；`spring-bean`：[Bean 生命周期与扩展点](../spring/spring-bean.md)。

## 3. 核心概念

- **切面（Aspect）**：切点（Pointcut）+ 通知（Advice）。
- **五种通知**：`@Before`、`@After`、`@AfterReturning`、`@AfterThrowing`、`@Around`。
- **切点表达式**：`execution(* com.example.service.*.*(..))`。
- **代理方式**：接口用 JDK 动态代理；无接口或 `proxyTargetClass=true` 用 CGLIB / Spring 6 的类代理（生成子类）。
- **代理边界**：外部调用经代理才生效；同类内部 `this.method()` 直接调用目标方法，绕过代理。
- **非 public 方法（重要修正）**：**不能一概说「非 public 方法不生效」**——
  - JDK 动态代理只能代理**接口方法**（接口方法必须 public）；
  - CGLIB / Spring 6 类代理通过**子类覆写**实现，能代理 **protected、包级可见**的方法（子类可覆写），只有 **private / static / final** 方法不能被覆写、才一定不生效；
  - Spring 6 的类代理在字节码层（ASM）对 final 方法也有更细的支持边界，具体以 Spring 版本与代理方式为准。

## 4. 底层原理

AOP 代理在 `BeanPostProcessor.postProcessAfterInitialization` 阶段生成（`AbstractAutoProxyCreator`）。JDK 代理只能代理接口，调用被 `InvocationHandler` 拦截；CGLIB 通过继承生成子类覆写方法。因此：`final` 类/方法不能被 CGLIB 代理；**JDK 代理只能拦接口的 public 方法，而 CGLIB/Spring 6 类代理可以拦 protected、包级可见方法**（private/static/final 不可覆写，一定不生效）；同类内部调用不经过代理对象，切面自然不生效。

## 5. 执行流程

外部调用代理对象 → 拦截器链（按通知类型执行）→ 调用目标方法 → 返回/异常 → 后置通知 → 返回结果。内部调用：目标方法里 `this.x()` → 直接调用，不经过代理。

## 6. 代码示例

[SpringAopDemo.java](../examples/SpringAopDemo.java)：迷你 AOP 代理触发 Before/AfterReturning/AfterThrowing、异常原样透传、同类内部调用不触发切面、JDK 代理实现接口、切点匹配。

```powershell
java 05-framework/examples/SpringAopDemo.java
```

期望 `PASS SpringAopDemo`。

## 7. 实战练习

1. 为 `OrderService` 接口写代理，记录 `Before`/`AfterReturning`；
2. 目标方法抛异常，断言 `AfterThrowing` 触发且异常原样透传；
3. 写一个 `selfCall()` 内部直接调用另一方法，断言内部调用不触发切面；
4. 断言代理对象 `Proxy.isProxyClass` 为 true 且 `instanceof` 接口；
5. 说明"同类内部调用事务失效"与代理边界的关系。

## 8. 常见问题

- 同类内部调用 `@Transactional`/`@Cacheable` 失效（不走代理）。
- 非 public 方法不能被代理（CGLIB 可代理 protected/包级但事务通常只配 public）。
- `final` 类/方法无法 CGLIB 代理。
- 自调用里 `this` 不是代理对象，可注入自身代理或拆到另一个 Bean。
- 切面里吞异常会让 `AfterReturning` 误触发。

## 9. 性能与风险

代理调用有少量开销；切面逻辑应轻量（不要在切面里做远程调用）。切点表达式范围过大会代理过多 Bean，影响启动。异常处理要保留原因子，不要吞异常。切面顺序可通过 `@Order` 控制。

## 10. 面试问题

1. AOP 的通知类型有哪些？答：Before/After/AfterReturning/AfterThrowing/Around。
2. JDK 代理与 CGLIB 区别？答：接口代理 vs 子类代理；final 限制。
3. 为什么同类调用切面失效？答：不经过代理对象。
4. Spring AOP 在什么时候生成代理？答：`postProcessAfterInitialization`。
5. 如何让自调用生效？答：注入自身代理/拆 Bean/`AopContext.currentProxy()`。

## 11. 验收标准

示例通过；独立练习覆盖四种通知、异常透传、内部调用绕过；能解释代理边界。

## 12. 参考资料

- [Spring Framework Reference: AOP](https://docs.spring.io/spring-framework/reference/core/aop.html)
- [Spring 文档：AOP 代理](https://docs.spring.io/spring-framework/reference/core/aop/proxying.html)