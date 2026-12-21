---
title: 反射与动态调用
id: java-reflection
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-oop"]
tags: ["Java", "Reflection", "InvocationTargetException"]
estimated_hours: 3
---

# 反射与动态调用

## 1. 学习目标

能通过 `Class`/`Method`/`Field` 做动态调用，并用白名单限制可调用方法；正确处理 `NoSuchMethodException` 与 `InvocationTargetException`；知道反射的权限边界与性能代价。

## 2. 前置知识

`java-oop`：[封装、继承与多态](../oop/java-oop.md)。需要理解接口、多态、访问修饰符。

## 3. 核心概念

- `Class` 获取方式：`obj.getClass()`、`T.class`、`Class.forName(...)`。
- **`getMethod`** 只找 public（含继承）；**`getDeclaredMethod`** 找本类所有可见性（不含继承）。
- 调用：`method.invoke(target, args)`；静态方法 target 可为 null。
- 异常：方法不存在抛 `NoSuchMethodException`；目标方法抛出的异常被包装为 `InvocationTargetException`，必须 `getCause()` 看根因。
- **白名单**：只允许调用注册表中的方法（防任意反射调用）。

## 4. 底层原理

`Class` 对象由 JVM 维护，包含元数据。`Method.invoke` 会做访问检查并走字节码调用（无法被 JIT 内联为直接调用），所以比直接调用慢；`Method`/`Field` 可缓存避免重复查找。`setAccessible(true)` 可绕过访问控制；Java 9+ 模块系统与 Java 21 强封装会限制对 JDK 内部类的反射，业务类通常不受影响。反射写 `final`/不可变对象字段可能失败或被限制。

## 5. 执行流程

拿到 `Class` → 查 `Method`（按方法名 + 参数类型）→ 白名单校验 → `invoke` → 捕获 `InvocationTargetException` 取 cause → 还原为业务异常或上抛。

## 6. 代码示例

[ReflectionDemo.java](../examples/ReflectionDemo.java)：白名单内/外调用、`getMethod` 只找 public、静态方法 `invoke(null, ...)`、`NoSuchMethodException`、`InvocationTargetException` 取 cause、`getDeclaredMethod` + `setAccessible` 仅演示。

```powershell
java 01-java-core/examples/ReflectionDemo.java
```

期望 `PASS ReflectionDemo`。

## 7. 实战练习

实现白名单反射执行器：
1. 只允许 `add`/`staticDouble`/`fail` 三个方法，其它抛 `SecurityException`；
2. 方法不存在 → `NoSuchMethodException`；
3. 目标方法抛 `IllegalStateException` → 包装异常取 cause 后消息为 `boom`；
4. 静态方法可用 `null` target 调用；
5. 写一句注释说明为什么私有方法不应开放给白名单。

## 8. 常见问题

- `InvocationTargetException` 直接打印通常只有"null"或包装信息，必须 `getCause()`。
- `getMethod` 找不到非 public 方法；`getDeclaredMethod` 才有。
- 方法参数类型是 `int.class` 不是 `Integer.class`（自动装箱不算匹配）。
- 反射破坏封装，业务代码不应拿反射绕过私有访问。
- 反射调用有性能开销，高频路径要缓存 `Method` 对象。

## 9. 性能与风险

反射调用比直接调用慢数倍到数量级（JIT 难内联），高频路径可缓存 `Method`/`Field` 或改用方法句柄/接口。安全风险：任意类名/方法名来自外部输入会形成"反射注入"，必须白名单 + 类型/参数校验。Java 21 的强封装下 `setAccessible` 对 JDK 内部类可能失败，应改用公开 API。

## 10. 面试问题

1. 获取 `Class` 的三种方式？答：getClass、`T.class`、Class.forName。
2. `getMethod` 与 `getDeclaredMethod` 的区别？答：public 含继承 vs 本类所有可见性不含继承。
3. 为什么反射调用抛的异常是 `InvocationTargetException`？答：包装目标异常，需 getCause。
4. 反射的性能问题与优化？答：难内联；缓存 Method、方法句柄。
5. 如何防止反射被滥用？答：白名单、参数类型校验、不开放私有方法。

## 11. 验收标准

示例通过；独立练习覆盖白名单、方法不存在、目标异常链；能解释权限与性能边界。

## 12. 参考资料

- [JDK 21 Class](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Class.html)
- [JDK 21 Method](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/reflect/Method.html)