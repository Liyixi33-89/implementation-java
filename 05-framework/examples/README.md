# Spring 生态 / examples

[返回模块](../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [SpringIntroDemo](SpringIntroDemo.java) | spring-intro | 迷你 DI 容器、构造器注入、接口替换、单例、缺失依赖 |
| [SpringBeanDemo](SpringBeanDemo.java) | spring-bean | 实例化 → BPP → 初始化 → afterInit → 单例 → 销毁 |
| [SpringAopDemo](SpringAopDemo.java) | spring-aop | Before/AfterReturning/AfterThrowing、异常透传、内部调用绕过 |
| [SpringTransactionDemo](SpringTransactionDemo.java) | spring-transaction | REQUIRED/REQUIRES_NEW/NESTED/SUPPORTS/MANDATORY/NEVER、自调用失效 |
| [BootIntroDemo](BootIntroDemo.java) | boot-intro | 统一响应、全局异常映射、幂等创建、Service 可测 |
| [SecurityDemo](SecurityDemo.java) | eng-security | 密码哈希、401/403/允许、服务端鉴权、审计不含明文 |
| [SpringMvcDemo](SpringMvcDemo.java) | spring-mvc | pre/post/afterCompletion、403/404、异常处理、400 |
| [ValidationDemo](ValidationDemo.java) | spring-validation | 必填/范围/正则、嵌套、分组、业务规则 |
| [MybatisDemo](MybatisDemo.java) | mybatis-execution | Mapper 代理、一级缓存、批量、N+1 |
| [BootConfigDemo](BootConfigDemo.java) | boot-config | 条件装配、缺失 Bean、import selector、Profile、Starter |
| [PoolLifecycleDemo](PoolLifecycleDemo.java) | boot-lifecycle-hikari | 借用/归还、池耗尽等待超时、连接泄漏、优雅停机摘流 |

以上为最小语义模拟，**未引入 Spring 依赖**；真实 Spring Boot 工程需按 `spring-intro` 的容器方式装配。