---
title: 自动配置与 Starter
id: boot-config
category: framework
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["spring-bean"]
tags: ["Spring Boot", "AutoConfiguration", "Starter"]
estimated_hours: 4
---

# 自动配置与 Starter

## 1. 学习目标

说清 `@SpringBootApplication` 的组成与自动配置导入机制；理解条件装配（`@ConditionalOnClass/Property/MissingBean`）；会写自定义 Starter（自动配置类 + imports 文件 + 配置属性）；知道 Profile 与配置覆盖顺序。

## 2. 前置知识

`spring-bean`：[Bean 生命周期与扩展点](../spring/spring-bean.md)。

## 3. 核心概念

- **`@SpringBootApplication`** = `@Configuration` + `@EnableAutoConfiguration` + `@ComponentScan`。
- **自动配置导入**：`AutoConfigurationImportSelector` 读取 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`。
- **条件装配**：`@ConditionalOnClass`（类存在）、`@ConditionalOnProperty`（属性匹配）、`@ConditionalOnMissingBean`（没有用户自定义 Bean 才生效）。
- **Starter**：依赖聚合 + 自动配置；用户引一个依赖即获得能力。
- **Profile**：`application-{profile}.yml` 覆盖 `application.yml`；`spring.profiles.active` 选择。
- **配置优先级（Spring Boot 3 外部化配置，由高到低，节选）**（SPRING-003）：
  1. `@TestPropertySource` / `@SpringBootTest(properties=...)` 测试属性；
  2. 命令行参数（`--server.port=8081`）；
  3. `SPRING_APPLICATION_JSON` 内的属性；
  4. ServletConfig / ServletContext 参数；
  5. JNDI（`java:comp/env`）；
  6. Java 系统属性（`System.getProperties()`，`-D...`）；
  7. 操作系统环境变量；
  8. `application-{profile}.properties/yml`（包外 `config/` 目录 > 包外 > 包内 `config/` > 包内）；
  9. `application.properties/yml`（同上目录优先级）；
  10. `@PropertySource`；
  11. 默认属性（`SpringApplication.setDefaultProperties`）。
  实际项目里最常用的是：**命令行 > 系统属性 > 环境变量 > profile 文件 > 默认文件**；测试属性在最高层。注意 Spring Boot 3 用 **Config Data API**（`spring.config.import`、`spring.config.location`、`spring.config.additional-location`）加载配置，不是旧的 `ConfigFileApplicationListener`。

## 4. 底层原理

Spring Boot 启动时 `@EnableAutoConfiguration` 的 `ImportSelector` 按 classpath 与属性条件筛选自动配置类并注册 BeanDefinition；条件注解由 `Condition` 接口在解析 BeanDefinition 时评估。`@ConditionalOnMissingBean` 依赖 Bean 注册顺序（自动配置在用户配置之后评估才有效）。配置加载用 `Environment` 抽象，profile 通过 `spring.profiles.active` 决定激活哪些文件。

## 5. 执行流程

启动 → `@SpringBootApplication` → 扫描用户组件 → 导入自动配置类 → 评估条件（类/属性/缺失 Bean）→ 注册 Bean → 绑定配置属性 → 启动完成。

## 6. 代码示例

[BootConfigDemo.java](../examples/BootConfigDemo.java)：条件评估（类存在、属性匹配）、`@ConditionalOnMissingBean`、属性值不匹配不生效、自动配置导入选择、Profile 覆盖、自定义 Starter 条件与属性绑定、无条件配置。

```powershell
java 05-framework/examples/BootConfigDemo.java
```

期望 `PASS BootConfigDemo`。示例是对条件装配语义的模拟，未引入 Spring Boot 依赖。

## 7. 实战练习

1. 写一个条件配置：类存在且属性 `app.cache.enabled=true` 才生效；
2. 已有自定义 Bean 时 `@ConditionalOnMissingBean` 应使其不生效；
3. 属性值不匹配时自动配置不生效；
4. 写出自定义 Starter：自动配置类 + `imports` 文件 + 属性类；
5. Profile：`prod` 覆盖 `db.url` 与 `log.level`。

## 8. 常见问题

- 自定义 Bean 被自动配置覆盖：自动配置用 `@ConditionalOnMissingBean` 但用户 Bean 顺序/类型不对。
- 忘记 imports 文件（Spring Boot 2.x 是 `spring.factories`，3.x 是 `AutoConfiguration.imports`）。
- 条件注解依赖类加载：类不存在时 `@ConditionalOnClass` 需用 `name` 属性避免链接错误。
- Profile 配置文件名拼错或未激活。
- Starter 里引入重型依赖（应可选 `optional`）。

## 9. 性能与风险

自动配置类过多会拖慢启动（可按需排除）。条件评估依赖组件扫描顺序。自定义 Starter 的配置属性要设默认值与校验，避免启动失败。不要用 `@ConditionalOnMissingBean` 掩盖依赖注入冲突。

## 10. 面试问题

1. 自动配置原理？答：`@EnableAutoConfiguration` + ImportSelector + 条件注解。
2. `@ConditionalOnMissingBean` 的作用？答：没有自定义 Bean 时自动配置才生效。
3. Starter 由哪些部分组成？答：依赖、自动配置类、imports 文件、属性类。
4. Spring Boot 2.x 与 3.x 自动配置注册文件区别？答：`spring.factories` vs `AutoConfiguration.imports`。
5. Profile 如何生效？答：`spring.profiles.active` 选择配置文件。

## 11. 验收标准

示例通过；独立练习覆盖三种条件、缺失 Bean、Starter 与 Profile；能说出自动配置的导入机制。

## 12. 参考资料

- [Spring Boot 文档：自动配置](https://docs.spring.io/spring-boot/reference/using/auto-configuration.html)
- [Spring Boot 文档：外部配置](https://docs.spring.io/spring-boot/reference/features/external-config.html)