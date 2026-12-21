---
title: 异常设计与资源关闭
id: java-exceptions
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-control"]
tags: ["Java", "Exception", "try-with-resources"]
estimated_hours: 3
---

# 异常设计与资源关闭

## 1. 学习目标

定义带错误码与 cause 的领域异常；正确使用 try-with-resources 保证资源关闭与异常链不丢失；区分可重试与不可重试失败。

## 2. 前置知识

`java-control`：[控制流与方法](../syntax/java-control.md)。需要会写方法、分支与提前返回。

## 3. 核心概念

- **Throwable 体系**：`Error`（JVM 级）、`Exception`（受检）、`RuntimeException`（非受检）。
- **cause chain**：包装异常必须传 `cause`，否则根因丢失。
- **suppressed**：try-with-resources 中 body 异常为主，close 异常进 `getSuppressed()`。
- **领域异常**：携带业务错误码（如 `IO_FAILED`），面向调用方可读。

## 4. 底层原理

受检异常是编译期规则（方法签名声明 `throws` 或捕获），运行时没有额外代价。try-with-resources 由编译器改写为嵌套 try-finally，close 按**逆序**执行；若 body 与 close 都抛异常，body 为主、close 进 suppressed。`close()` 若抛异常可能掩盖原异常，这是 suppressed 机制要解决的问题。

## 5. 执行流程

入口校验 → 资源获取（实现 `AutoCloseable`）→ 业务处理 → 离开作用域逆序关闭 → 若 body 抛异常，close 异常附为 suppressed → 上层按 `code` 与 `cause` 决定重试或返回。

## 6. 代码示例

[ExceptionsDemo.java](../examples/ExceptionsDemo.java)：`DomainException` 带 `code` 与 `cause`、try-with-resources 的关闭顺序、suppressed 异常、包装保留根因。

```powershell
java 01-java-core/examples/ExceptionsDemo.java
```

期望输出 `PASS ExceptionsDemo`。示例已登记并通过统一检查；通过只说明代码片段行为。

## 7. 实战练习

实现 `DomainException(String code, String message, Throwable cause)`，并完成：
1. 包装一个 `IOException`，断言 `getCause()` 为原异常；
2. 写两个 `AutoCloseable`，一个在 close 抛异常，断言 body 异常为主、close 进 suppressed；
3. 断言关闭顺序为逆序；
4. 定义"可重试"与"不可重试"错误码，让调用方按 `code` 分支。

## 8. 常见问题

- `catch (Exception e) { throw new RuntimeException(e.getMessage()); }` 丢 cause——应传 `e`。
- 吞异常（空 catch）会让故障不可见；至少记录并保留 traceId。
- 受检异常不要滥用；业务失败通常用非受检异常 + 错误码。
- `finally` 中 `return` 会覆盖原异常，禁止。
- 不要用异常控制正常流程（如用 `NumberFormatException` 做类型判断）。

## 9. 性能与风险

异常对象创建与栈填充有成本，不要在高频正常路径上抛异常。栈深度大时 `fillInStackTrace` 更贵（可用 `-XX:-OmitStackTraceInFastThrow` 观察 JIT 优化）。资源未关闭会造成句柄泄漏，连接池耗尽；`try-with-resources` 是首选，`finally` 手写关闭容易漏。

## 10. 面试问题

1. 受检与非受检异常怎么选？答：可恢复的外部失败用受检，编程错误/业务拒绝用非受检。
2. try-with-resources 的异常顺序？答：body 为主，close 进 suppressed，按逆序关闭。
3. 为什么包装异常必须传 cause？答：否则根因丢失，排障只能看顶层消息。
4. `finally` 里 return 有什么问题？答：覆盖 try 的异常与返回值。
5. 如何区分可重试失败？答：错误码 + 异常类型，重试需幂等。

## 11. 验收标准

示例通过；独立练习的 cause、suppressed、关闭顺序、错误码分支全部通过；能讲清受检/非受检选择。

## 12. 参考资料

- [JDK 21 Throwable](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Throwable.html)
- [JDK 21 AutoCloseable](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/AutoCloseable.html)