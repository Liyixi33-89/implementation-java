---
title: String 与字符串处理
id: java-strings
category: java-core
level: foundation
content_status: reviewed
verification: unverified
priority: high
prerequisites: ["java-types"]
tags: ["Java", "String", "StringBuilder"]
estimated_hours: 2
---

# String 与字符串处理

## 1. 学习目标

能区分 `==` 与 `equals`、正确使用 `split` 的 limit、在循环中用 `StringBuilder`、对日志输出做安全脱敏。

## 2. 前置知识

`java-types`：[类型、数值与转换](java-types.md)。

## 3. 核心概念

- `String` 不可变，拼接会产生新对象；编译期常量会进常量池。
- `split(regex, limit)` 的 `limit` 决定尾部空串如何处理：`-1` 保留全部、`0` 丢掉尾部空串。
- `StringBuilder` 可变，适合循环拼接；`StringBuffer` 线程安全但更慢。

## 4. 底层原理

`String` 内部是 `byte[]`（JDK 9+ 紧凑字符串，Latin-1 用 1 字节、含中文用 UTF-16 2 字节）。编译器把常量拼接折叠为常量；变量拼接在 JDK 9+ 用 `invokedynamic` 转发到 `StringConcatFactory`，循环中仍建议 `StringBuilder`。`==` 比较引用，`equals` 比较内容。

## 5. 执行流程

读取原始字符串 → 按输入长度校验（不信任外部输入）→ 处理 → 输出；日志类输出必须脱敏与限长。

## 6. 代码示例

[StringDemo.java](../examples/StringDemo.java)：不可变、`==` 与 `equals`、`split` limit、脱敏。

```powershell
java 01-java-core/examples/StringDemo.java
```

## 7. 实战练习

实现日志脱敏函数：手机号保留前 3 后 4、邮箱保留首字母与域名、超长文本截断到 200 字符并标记 `...[truncated]`。写出 null、空串、长度不足、中文截断（不切断代理对）的用例。

## 8. 常见问题

- `split(",")` 对 `"a,b,"` 得到长度 2，用 `split(",", -1)` 才保留尾部空串。
- 中文截断用 `substring` 可能切断代理对（emoji），应按 code point 处理。
- `String.format` 在循环内使用有性能成本。
- `intern()` 在不受控输入上可能导致 Metaspace 压力，不要用于外部请求数据。

## 9. 性能与风险

日志中输出未脱敏的手机号、密码、token 是常见数据泄露来源。超长字符串拼接与正则回溯可能导致 CPU 飙升，正则要避免嵌套量词。

## 10. 面试问题

1. `==` 与 `equals` 的区别？答题包含引用比较、内容比较、常量池。
2. 循环里 `s += x` 为什么慢？答题包含不可变、反复创建对象、StringBuilder。
3. `split(regex)` 与 `split(regex, -1)` 的差别？答题包含尾部空串。
4. 为什么不该对用户输入调用 `intern`？答题包含常量池/元空间压力。

## 11. 验收标准

示例通过；独立练习五类边界全部覆盖（含中文截断）；能解释 `==` 与 `equals`。

## 12. 参考资料

- [JDK 21 String](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/String.html)
- [JDK 21 StringBuilder](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/StringBuilder.html)