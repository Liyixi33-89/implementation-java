---
title: 依赖注入与模块边界
id: spring-intro
category: framework
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-oop", "java-annotations"]
tags: ["Spring", "DI", "IOC"]
estimated_hours: 3
---

# 依赖注入与模块边界

## 1. 学习目标

用构造器注入组装订单服务；通过接口替换依赖实现（无需修改业务类）；理解 IOC 容器如何解析依赖、单例与缺失依赖的失败方式；让业务类不依赖 HTTP 协议类型。

## 2. 前置知识

`java-oop`：[封装、继承与多态](../../01-java-core/oop/java-oop.md)；`java-annotations`：[注解与运行时解析](../../01-java-core/annotations/java-annotations.md)。

## 3. 核心概念

- **IOC**：对象创建与依赖组装交给容器。
- **依赖注入**：构造器注入（推荐，依赖不可变、易测试）、setter 注入、字段注入（不推荐）。
- **单例**：默认每个 bean 一个实例；业务类应无状态。
- **接口依赖**：业务编排依赖接口，实现可替换。
- **缺失依赖**：容器启动/获取时明确失败，不返回 null。

## 4. 底层原理

Spring 扫描 `@Component`/`@Service` 等注解（或 `@Bean` 配置），生成 `BeanDefinition`，实例化时按类型解析构造器参数，必要时按名称 `@Qualifier` 消歧；单例放入 `singletonObjects` 缓存。构造器注入在实例化时一次性完成依赖解析，循环依赖会直接失败（构造器注入无法提前暴露半成品）。

## 5. 执行流程

定义接口 → 实现类标注注解 → 容器扫描并注册 → 获取 bean 时按构造器递归解析依赖 → 返回单例 → 业务方法调用接口。

## 6. 代码示例

[SpringIntroDemo.java](../examples/SpringIntroDemo.java)：迷你容器按类型注册与构造器注入、接口替换（真实网关 vs 失败网关）、单例校验、缺失依赖抛异常、业务类不含 HTTP 类型。

```powershell
java 05-framework/examples/SpringIntroDemo.java
```

期望 `PASS SpringIntroDemo`。示例是最小 DI 容器，不引入 Spring 依赖。

## 7. 实战练习

组装订单服务：
1. 定义 `OrderRepository`/`PaymentGateway` 接口与两个实现；
2. 用构造器注入 `OrderService`，断言依赖缺失时容器报错；
3. 替换 `PaymentGateway` 为失败实现，断言业务返回 `PAYMENT_FAILED` 且未写入仓储；
4. 断言同一类型两次获取是同一单例；
5. 检查 `OrderService` 不依赖任何 HTTP 类型（字段/构造器参数）。

## 8. 常见问题

- 字段注入（`@Autowired` 直接标字段）导致测试需要反射/容器。
- 业务类里注入 `HttpServletRequest`/`HttpExchange`——业务不可测、耦合协议。
- 单例里存可变状态 → 并发串数据。
- 构造器注入循环依赖 → 启动失败（Spring Boot 默认禁止循环依赖）。
- 用 `@Qualifier` 或 `@Primary` 消歧，不要多个同类型 bean 直接注入。

## 9. 性能与风险

单例无状态 → 线程安全；容器启动时创建（默认非懒加载），启动耗时与 bean 数量相关。风险：依赖过多（构造器参数 10+）说明职责过大；`@Lazy` 掩盖循环依赖问题；反射/代理有少量开销。

## 10. 面试问题

1. IOC 与 DI 的关系？答：IOC 是思想，DI 是实现方式之一。
2. 构造器注入与字段注入的区别？答：依赖不可变/可测试 vs 隐式。
3. 为什么业务类不该依赖 HTTP 类型？答：耦合协议、无法单测。
4. 单例 bean 线程安全吗？答：无状态安全，有状态需同步。
5. 循环依赖怎么处理？答：重构职责/`@Lazy`，不要硬绕。

## 11. 验收标准

示例通过；独立练习覆盖构造器注入、接口替换、单例、缺失依赖；业务类无 HTTP 依赖。

## 12. 参考资料

- [Spring Framework Reference: IoC](https://docs.spring.io/spring-framework/reference/core/beans.html)
- [Spring 文档：依赖注入](https://docs.spring.io/spring-framework/reference/core/beans/dependencies/factory-collaborators.html)