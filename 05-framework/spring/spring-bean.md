---
title: Bean 生命周期与扩展点
id: spring-bean
category: framework
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["spring-intro"]
tags: ["Spring", "Bean", "Lifecycle"]
estimated_hours: 4
---

# Bean 生命周期与扩展点

## 1. 学习目标

说清 Bean 从实例化到销毁的完整顺序；知道 `BeanPostProcessor` 在初始化前后插入的位置；理解 `InitializingBean`/`@PostConstruct`/`DisposableBean`/`@PreDestroy` 的调用时机；知道单例的线程安全前提是无状态。

## 2. 前置知识

`spring-intro`：[依赖注入与模块边界](spring-intro.md)。

## 3. 核心概念

- **生命周期**：实例化（构造器注入）→ 属性填充 → `BeanPostProcessor.postProcessBeforeInitialization` → 初始化（`@PostConstruct` → `InitializingBean.afterPropertiesSet` → 自定义 init）→ `BeanPostProcessor.postProcessAfterInitialization` → 使用 → 销毁（`@PreDestroy` → `DisposableBean.destroy`）。
- **`BeanPostProcessor`**：对所有 Bean 生效的后处理，AOP 代理就是在 `postProcessAfterInitialization` 阶段创建的（`AbstractAutoProxyCreator`）。
- **`BeanFactoryPostProcessor`**：在 Bean 实例化之前修改 BeanDefinition（更早）。
- **`FactoryBean`**：自身是一个工厂，`getObject()` 返回真正对象。
- **销毁**：仅单例 Bean 会在容器关闭时调用销毁回调。

## 4. 底层原理

`AbstractAutowireCapableBeanFactory` 驱动：`createBeanInstance` → `populateBean` → `initializeBean`（依次调用 BPP before、初始化、BPP after）→ 放入单例池。`@PostConstruct` 由 `CommonAnnotationBeanPostProcessor` 处理。AOP 代理在 `postProcessAfterInitialization` 产生，所以代理对象是在初始化后替换的。构造器注入无法提前暴露引用，因此循环依赖在构造器注入下无解。

## 5. 执行流程

获取 Bean → 实例化 → 依赖注入 → BPP before → `@PostConstruct` → `afterPropertiesSet` → BPP after（可能生成代理）→ 放入单例池 → 使用时拿到的可能是代理对象 → 容器关闭时销毁。

## 6. 代码示例

[SpringBeanDemo.java](../examples/SpringBeanDemo.java)：迷你容器记录实例化、BPP before/after、`@PostConstruct`、`afterPropertiesSet`、单例、`DisposableBean`+`@PreDestroy` 的顺序；构造器注入同一实例。

```powershell
java 05-framework/examples/SpringBeanDemo.java
```

期望 `PASS SpringBeanDemo`。示例是最小语义模拟，未引入 Spring 依赖。

## 7. 实战练习

1. 写一个 Bean 实现 `InitializingBean` + `DisposableBean` 并带 `@PostConstruct`/`@PreDestroy`，记录所有回调顺序；
2. 写一个 `BeanPostProcessor` 在 `afterInit` 打印 Bean 名称；
3. 断言单例两次获取是同一实例；
4. 断言构造器注入拿到的是同一个依赖实例；
5. 说明 AOP 代理是在哪个回调阶段生成的。

## 8. 常见问题

- 在构造器里用 `@Autowired` 字段做业务 → 字段还没注入。
- `@PostConstruct` 在构造器之后、BPP before 之后执行（不是实例化前）。
- 原型 Bean 的销毁回调不会自动调用。
- 单例 Bean 有可变字段 → 并发串数据。
- 循环依赖：构造器注入无法解决（`@Lazy` 或重构为 setter/字段注入）。

## 9. 性能与风险

单例在启动时创建（默认非懒加载），启动时间随 Bean 数量增长；`@Lazy` 可延迟但会掩盖循环依赖。BPP 对所有 Bean 生效，逻辑要轻量。销毁回调中的异常会被记录但不影响其他 Bean 的销毁。

## 10. 面试问题

1. Bean 生命周期有哪几步？答：实例化、注入、BPP before、初始化、BPP after、销毁。
2. `@PostConstruct` 与 `afterPropertiesSet` 谁先？答：`@PostConstruct` 先。
3. `BeanPostProcessor` 的作用？答：初始化前后处理，AOP 代理在此生成。
4. `BeanFactoryPostProcessor` 与 BPP 的区别？答：修改 BeanDefinition vs 处理 Bean 实例。
5. 单例 Bean 线程安全吗？答：无状态安全。

## 11. 验收标准

示例通过；独立练习覆盖生命周期顺序、BPP、单例、销毁；能画出完整流程图。

## 12. 参考资料

- [Spring Framework Reference: Bean 生命周期](https://docs.spring.io/spring-framework/reference/core/beans/factory-nature.html)
- [Spring 文档：BeanPostProcessor](https://docs.spring.io/spring-framework/reference/core/beans/factory-extension.html#beans-factory-extension-bpp)