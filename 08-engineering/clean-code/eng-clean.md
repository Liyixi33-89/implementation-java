---
title: 可读性与异常边界
id: eng-clean
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-exceptions"]
tags: ["Clean Code", "Readability", "Exceptions"]
estimated_hours: 4
---

# 可读性与异常边界

## 1. 学习目标

用有意义的名字与短函数表达意图；用守卫子句消灭深层嵌套；把底层异常转换为带错误码的业务异常且不泄露内部细节；用枚举/常量替代魔法数字；用防御性拷贝保护不可变状态。

## 2. 前置知识

`java-exceptions`：[异常与资源管理](../../01-java-core/exceptions/java-exceptions.md)。

## 3. 核心概念

- **命名**：名字说明"是什么/为什么"，避免 `d`、`s`、`tmp`；布尔/方法名体现意图。
- **守卫子句**：先处理非法输入并提前返回/抛异常，主流程保持直线（减少缩进层级）。
- **短函数**：一个函数只做一件事；长方法按步骤拆成小函数（小计 / 折扣 / 总计）。
- **异常边界**：底层异常（SQL/IO/第三方）在边界处转换为业务异常，带错误码与可读消息，不泄露堆栈与 SQL。
- **不用异常做控制流**：可预期的失败用返回值/错误码/枚举表达。
- **魔法数字**：用有名字的常量或枚举（`Priority.HIGH` 而非 `2`）。
- **防御性拷贝**：构造时 `List.copyOf`，返回不可变视图，避免外部修改内部状态。
- **注释**：解释"为什么"而非"做什么"；代码能自解释时不要注释。

## 4. 底层原理

可读性是维护成本的核心：读者（包括未来的你）在最短时间理解意图。守卫子句通过减少控制流嵌套降低认知负荷。异常边界防止实现细节向上泄漏（安全与可维护性）；错误码让调用方能程序化处理。防御性拷贝在 Java 中与不可变集合结合可降低并发与修改风险。

## 5. 执行流程

读代码 → 识别命名模糊/长函数/深嵌套/异常泄露/魔法数字 → 重命名、拆函数、加守卫子句、包异常、抽枚举、加防御性拷贝 → 测试回归行为不变。

## 6. 代码示例

[CleanCodeDemo.java](../examples/CleanCodeDemo.java)：差命名 `d(int[])` 少算一个元素 vs 意图命名 + 参数校验；守卫子句与错误码（INVALID_ARG/INVALID_QUANTITY）；底层 SQL 异常转为 `ORDER_SAVE_FAILED` 且消息不含底层细节；`Priority` 枚举替代魔法数字；长方法拆小计/折扣/总计；不可变快照防御外部修改；不用异常做控制流。

```powershell
java 08-engineering/examples/CleanCodeDemo.java
```

期望 `PASS CleanCodeDemo`。

## 7. 实战练习

1. 把 `d(int[] a)` 改写成 `averageOfFirst(values, count)` 并校验 count 范围；
2. 用守卫子句实现 `processOrder`，非法输入抛带错误码的业务异常；
3. 仓储抛 `IllegalStateException("db driver: ...")` 时转换为业务异常且消息不含"db driver"；
4. 把 `priority == 2` 改成 `Priority` 枚举；
5. 快照构造后修改原列表，断言快照不变、返回列表不可变。

## 8. 常见问题

- 一个方法 200 行、5 层嵌套 if。
- 异常吞掉（空 catch）或把所有异常都转成 `Exception`。
- `catch (Exception e) { throw new RuntimeException("error"); }` 丢失原始信息与错误码。
- 用异常表示可预期的业务分支（库存不足是正常分支）。
- 返回内部可变集合，调用方修改后影响对象状态。

## 9. 性能与风险

过度防御性拷贝大集合有成本（可返回不可变视图）。异常构造有栈开销，不要在高频正常路径靠异常控制流程。日志里不要打印敏感信息。错误码要有文档，避免同一含义多个码。

## 10. 面试问题

1. 什么是守卫子句？答：提前校验并返回/抛出，减少嵌套。
2. 如何设计异常边界？答：底层异常转业务异常，带 code，屏蔽内部细节。
3. 为什么不用异常做控制流？答：异常开销大、语义不清。
4. 什么是防御性拷贝？答：构造与返回时复制，防外部修改。
5. 好代码需要注释吗？答：解释为什么需要，做什么应由代码表达。

## 11. 验收标准

示例通过；独立练习能重构一段深层嵌套代码并消除魔法数字；能写出统一错误码业务异常。

## 12. 参考资料

- [Clean Code（Bob Martin）](https://www.oreilly.com/library/view/clean-code-a/9780136083238/)
- [Effective Java（Bloch）](https://www.oreilly.com/library/view/effective-java/9780134686097/)