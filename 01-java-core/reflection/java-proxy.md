---
title: JDK 动态代理
id: java-proxy
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-reflection"]
tags: ["Java", "Proxy", "InvocationHandler"]
estimated_hours: 3
---

# JDK 动态代理

## 1. 学习目标

用 `Proxy.newProxyInstance` + `InvocationHandler` 为接口生成代理；实现耗时统计/日志等横切逻辑；正确处理异常透传与 `Object` 方法（`toString`/`equals`/`hashCode`）；知道 JDK 代理只能代理接口（类代理需 CGLIB）。

## 2. 前置知识

`java-reflection`：[反射与动态调用](java-reflection.md)。需要会用 `Method.invoke` 与异常包装。

## 3. 核心概念

- **JDK 动态代理**：运行时生成实现指定接口的 `$Proxy` 类，所有调用转到 `InvocationHandler.invoke`。
- **`InvocationHandler`**：`invoke(proxy, method, args)`；可做前置/后置/异常处理。
- **只能代理接口**：`Proxy.newProxyInstance` 的接口参数必须非空；类代理需 CGLIB/ByteBuddy。
- **`Object` 方法**：`toString/equals/hashCode` 也会走 `invoke`，通常透传给目标对象，不纳入业务统计。

## 4. 底层原理

`Proxy` 在运行时按接口生成类名 `jdk.proxy...$ProxyN` 的字节码，覆写接口方法并调用 handler。代理类是 `final` 且继承 `Proxy`，所以不能继承别的类。`Method` 对象来自接口方法声明；对 `Object` 方法，`method.getDeclaringClass()` 是 `Object.class`。`InvocationHandler` 抛出的异常会原样传给调用方——但如果用 `method.invoke` 调目标，目标异常会被包装为 `InvocationTargetException`，需要 `getCause()` 还原，否则调用方会看到奇怪的反射异常。

## 5. 执行流程

调用代理方法 → 进入 `InvocationHandler.invoke` → 若为 `Object` 方法直接透传 → 否则记录/环绕 → `method.invoke(target, args)` → 异常时 `getCause()` 还原透传 → 返回结果。

## 6. 代码示例

[ProxyDemo.java](../examples/ProxyDemo.java)：耗时记录代理（调用名记录）、`toString` 等 Object 方法透传不拦截、异常原样透传、`Proxy.isProxyClass` 识别、代理实现接口检查。

```powershell
java 01-java-core/examples/ProxyDemo.java
```

期望 `PASS ProxyDemo`。

## 7. 实战练习

为 `UserService` 接口实现耗时代理：
1. 记录方法调用顺序（`findUser` 前/后）；
2. 目标方法抛 `IllegalStateException` → 调用方收到原因子不是 `InvocationTargetException`；
3. `toString()` 透传目标实现，且不记录业务调用；
4. 断言 `proxy instanceof UserService` 且 `Proxy.isProxyClass(proxy.getClass())`；
5. 写注释说明为什么不能对普通类使用 JDK 代理。

## 8. 常见问题

- 目标异常没取 `getCause()` → 调用方看到 `InvocationTargetException`。
- 忘记处理 `toString/equals/hashCode` → `hashCode` 走业务逻辑或死循环。
- 代理里调用 `proxy.toString()` 可能递归调用 handler。
- JDK 代理只能代理接口；`final` 类无法被 CGLIB 代理。
- 代理类名/接口变化会影响序列化；代理对象不要当参数传给不可控外部。

## 9. 性能与风险

JDK 代理调用有额外方法分派开销，但现代 JVM 优化后可接受；高频调用可缓存 `Method`。风险：代理层做重逻辑（远程调用、事务）需注意异常语义与超时；`InvocationHandler` 中抛异常会让代理链短路；代理对象与目标对象身份不同（`equals` 语义需谨慎）。

## 10. 面试问题

1. JDK 动态代理与 CGLIB 的区别？答：接口代理 vs 继承类代理；final 类不能 CGLIB。
2. 为什么调用方会看到 `InvocationTargetException`？答：`method.invoke` 包装目标异常，需 getCause。
3. Object 方法如何代理？答：`method.getDeclaringClass()==Object.class` 透传。
4. 代理在 Spring AOP 中的应用？答：AOP 默认用代理类，接口用 JDK 代理，类用 CGLIB。
5. 动态代理的性能问题？答：反射 invoke 开销，缓存 Method 或方法句柄优化。

## 11. 验收标准

示例通过；独立练习覆盖耗时记录、异常透传、Object 方法；能解释接口代理限制。

## 12. 参考资料

- [JDK 21 Proxy](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/reflect/Proxy.html)
- [JDK 21 InvocationHandler](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/reflect/InvocationHandler.html)