---
title: ServiceLoader 与 SPI
id: java-spi
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: medium
prerequisites: ["java-oop"]
tags: ["Java", "SPI", "ServiceLoader"]
estimated_hours: 2
---

# ServiceLoader 与 SPI

## 1. 学习目标

用 `ServiceLoader` 按 `META-INF/services/<接口全限定名>` 加载接口的多个实现；知道 providers 文件路径、每行一个实现类、加载失败（缺配置、类不存在）的语义；能解释 SPI 与反射的关系。

## 2. 前置知识

`java-oop`：[封装、继承与多态](../oop/java-oop.md)。需要理解接口与多实现。

## 3. 核心概念

- **SPI**：Service Provider Interface，接口提供方定义接口，实现方通过 `META-INF/services/` 注册。
- **`ServiceLoader.load(接口)`**：按 ClassLoader 查找 providers 并惰性迭代。
- **providers 文件**：路径 `META-INF/services/<接口二进制名>`，每行一个实现类全限定名。
- **失败语义**：配置缺失 → 加载到空（不抛异常）；类不存在/无法实例化 → 迭代时抛 `ServiceConfigurationError`（`Error`）。
- **要求**：实现类需公共无参构造（`ServiceLoader` 会实例化）。

## 4. 底层原理

`ServiceLoader` 通过 `classLoader.getResources("META-INF/services/" + service.getName())` 找到所有配置文件，解析每行的实现类名，`Class.forName` 加载并 `getConstructor().newInstance()` 实例化。它是 JDBC 驱动加载（`DriverManager`）、日志门面（SLF4J）等机制的基础。实现可以跨 jar；同一接口可有多个实现。

## 5. 执行流程

接口 `PaymentPlugin` → 实现 `AlipayPlugin`/`WechatPlugin` → 在 `META-INF/services/...PaymentPlugin` 中列实现类 → `ServiceLoader.load(PaymentPlugin.class)` → 遍历 `for (PaymentPlugin p : loader)` → 调接口方法。

## 6. 代码示例

[SpiDemo.java](../examples/SpiDemo.java)：用临时目录写入真实 `META-INF/services` 文件并 `URLClassLoader` 加载两个实现、缺失配置返回空、类不存在抛 `ServiceConfigurationError`、坏实现调用时抛业务异常、临时目录清理。

```powershell
java 01-java-core/examples/SpiDemo.java
```

期望 `PASS SpiDemo`。

## 7. 实战练习

1. 定义 `PaymentPlugin` 接口与两个实现，写 `META-INF/services/...` 文件；
2. 用 `ServiceLoader` 加载并断言名字集合；
3. 断言缺失配置文件时返回 0 个（不抛异常）；
4. providers 中写一个不存在的类名，断言 `ServiceConfigurationError`；
5. 写一句注释说明为什么实现类需要公共无参构造。

## 8. 常见问题

- 文件路径写错（`META-INF/services` 拼写/接口全限定名）→ 加载不到实现且没有报错。
- 实现类没有公共无参构造 → `ServiceConfigurationError`。
- `ServiceLoader` 是惰性的，异常在迭代时才抛出。
- 误以为 SPI 是"自动扫描所有类"——它只读 providers 文件。
- 多个实现需要选择时，要靠优先级/名称，而不是假设顺序（文件顺序可能不稳定，依实现）。

## 9. 性能与风险

`ServiceLoader` 每次迭代会实例化实现；不要每次请求都 `ServiceLoader.load`（可缓存）。风险：providers 文件被篡改 → 加载任意类（依赖 classpath 边界）；实现类抛异常会影响调用方，需隔离；跨 jar 重复 providers 可能加载重复实现。

## 10. 面试问题

1. SPI 是什么？和 API 的区别？答：接口由提供方定义，实现由使用方提供（可扩展）。
2. `ServiceLoader` 如何发现实现？答：读 `META-INF/services` 配置文件。
3. 配置缺失会怎样？类不存在会怎样？答：空 vs `ServiceConfigurationError`。
4. 为什么需要公共无参构造？答：ServiceLoader 反射实例化。
5. 举一个 JDK 中的 SPI 例子？答：JDBC `DriverManager`、日志门面。

## 11. 验收标准

示例通过；独立练习覆盖两个插件、缺失配置、类不存在；能解释 providers 文件与失败语义。

## 12. 参考资料

- [JDK 21 ServiceLoader](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ServiceLoader.html)
- [JDK 21 Module API 之 providers](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/spi/package-summary.html)