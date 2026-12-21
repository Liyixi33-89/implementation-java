---
title: 测试用例与 JUnit 思维
id: eng-junit
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-exceptions"]
tags: ["JUnit", "Testing", "Boundary"]
estimated_hours: 3
---

# 测试用例与 JUnit 思维

## 1. 学习目标

为订单规则写参数化测试；覆盖正常、边界、失败三类用例；能判断一个测试是否"真的会失败"（避免恒真断言）；知道 JUnit 5 的基本注解与断言模型。

## 2. 前置知识

`java-exceptions`：[异常设计与资源关闭](../../01-java-core/exceptions/java-exceptions.md)。

## 3. 核心概念

- **测试三要素**：准备（Arrange）→ 执行（Act）→ 断言（Assert）。
- **JUnit 5**：`@Test`、`@ParameterizedTest`、`@ValueSource`/`@CsvSource`、`@BeforeEach`、`assertAll`、`assertThrows`。
- **边界值**：最小/最大、0、负数、空集合、null、刚好越界。
- **失败用例**：断言异常类型与消息；不能只测 happy path。
- **可重复**：测试不依赖时间/网络/随机数/执行顺序。

## 4. 底层原理

测试运行器逐个执行用例，捕获 `AssertionError`/异常标记失败，继续执行其它用例。参数化测试把同一逻辑套多组输入。恒真断言（如 `assertTrue(true)`、`or true`）让测试永远通过，等同于没有测试；必须能证明"改坏实现时测试会失败"。

## 5. 执行流程

列出输入空间 → 选等价类与边界 → 写断言 → 故意引入缺陷看测试是否失败（mutation 思维）→ 修复后全绿 → 保留回归用例。

## 6. 代码示例

[JUnitDemo.java](../examples/JUnitDemo.java)：最小测试运行器、`OrderRules.total` 的参数化表（正常/边界/拒绝/溢出）、失败被捕获并报告、单用例失败不阻断其它用例、`assertThrows` 验证异常。

```powershell
java 08-engineering/examples/JUnitDemo.java
```

期望 `PASS JUnitDemo`。

## 7. 实战练习

为订单总数规则（价格分、数量 1..10、折扣 0..100、溢出显式失败）写测试：
1. 正常折扣；
2. 数量 1 与 10、折扣 0 与 100；
3. 数量 0、11；折扣 -1、101；负价格；
4. 溢出抛 `ArithmeticException`；
5. 把实现中的 `> 0` 改成 `>= 0`，确认测试会失败（记录哪条用例失败）。

## 8. 常见问题

- 只测 happy path，异常路径没测。
- 用 `Thread.sleep` 等异步结果导致 flaky。
- 测试依赖共享可变状态与执行顺序。
- 断言 `assertTrue(true)` 或只打印不校验。
- 测试名称看不出行为（`test1`）。

## 9. 性能与风险

单元测试应快（毫秒级）、无外部依赖；集成测试（数据库/MQ）放另一层（见 `eng-it`）。测试数据要覆盖边界但不制造无意义的组合爆炸；对浮点用容差、对金额用精确十进制断言。并发测试要有超时与退出。

## 10. 面试问题

1. 什么是好的单元测试？答：快、独立、可重复、覆盖边界、能失败。
2. `@ParameterizedTest` 解决什么？答：同一逻辑多组输入。
3. 如何测异常？答：`assertThrows` 断言类型与消息。
4. 如何避免 flaky 测试？答：不依赖时间/网络/顺序，使用确定性同步。
5. 单元测试与集成测试的区别？答：依赖与范围不同。

## 11. 验收标准

示例通过；独立练习覆盖四类用例；能演示"改坏实现测试变红"；能说出至少三种反模式。

## 12. 参考资料

- [JUnit 5 用户指南](https://junit.org/junit5/docs/current/user-guide/)
- [JUnit 5 Assertions](https://junit.org/junit5/docs/current/api/org.junit.jupiter.api/org/junit/jupiter/api/Assertions.html)