---
title: 控制流与方法
id: java-control
category: java-core
level: foundation
content_status: reviewed
verification: unverified
priority: high
prerequisites: ["java-types"]
tags: ["Java", "控制流", "参数校验"]
estimated_hours: 2
---

# 控制流与方法

## 1. 学习目标

能把业务规则写成"先校验、再计算、失败立即返回"的方法；覆盖空输入、非法参数、越界与循环终止。

## 2. 前置知识

`java-types`：[类型、数值与转换](java-types.md)。需要会判断整型溢出与十进制运算。

## 3. 核心概念

- **守卫条件**：方法开头拒绝非法输入，减少嵌套。
- **分支表达式**：`switch` 支持表达式形式，要求覆盖所有情况。
- **循环三要素**：初值、终止条件、步进；三者任一不变量被破坏就可能死循环。
- **方法契约**：参数前置条件、返回值、异常三者写清。

## 4. 底层原理

`if`/`switch` 编译为条件跳转；`switch` 对枚举/字符串生成查找逻辑。循环在字节码层面是条件跳转 + 回边，`for` 与 `while` 可等价改写。Java 的 `int` 加法溢出静默回绕，所以循环变量跨 `Integer.MAX_VALUE` 区间时要么用 `long`，要么显式设计终止。

## 5. 执行流程

```mermaid
flowchart TD
    A[入口] --> B{参数 null 或空?}
    B -->|是| R[返回确定结果或抛异常]
    B -->|否| C{每项合法?}
    C -->|否| R
    C -->|是| D[累加/计算]
    D --> E[返回结果]
```

## 6. 代码示例

[ControlFlowDemo.java](../examples/ControlFlowDemo.java)：守卫条件、`switch` 表达式、循环终止与越界拒绝。

```powershell
java 01-java-core/examples/ControlFlowDemo.java
```

预期包含 `PASS ControlFlowDemo`。

## 7. 实战练习

实现"从 1 到 N，步长 K 求和"：N 与 K 均须为正；N 很大时不允许溢出；不合法输入抛 `IllegalArgumentException`。写出空输入、N=0、K=0、N=Integer.MAX_VALUE 四个用例。

## 8. 常见问题

- 空集合与 `null` 是两种输入，要明确约定，不能一个返回 0 一个抛异常而文档不写。
- `switch` 表达式中漏写 `default` 时，枚举新增值会编译失败——这是好处，别用 `default` 掩盖它。
- 循环条件里做耗时计算（如 `list.size()` 每次重算）不是正确性问题，但可读性差应先提局部变量。

## 9. 性能与风险

校验越早越好：把非法数据挡在入口，避免进入循环或调用下游。循环内避免不必要的对象创建与重复计算；不要为了"看起来快"提前优化，先用测量说话。

## 10. 面试问题

1. 为什么推荐守卫条件而不是多层 `if-else`？答题包含嵌套深度、可读性、异常路径可见性。
2. `int` 循环到 `Integer.MAX_VALUE` 会发生什么？答题包含静默回绕导致死循环。
3. `switch` 表达式与语句式 `switch` 的差别？答题包含返回值、穿透（fallthrough）与穷尽性检查。

## 11. 验收标准

示例通过；独立练习的四个边界用例全部覆盖；能解释守卫条件与循环终止。达标后再记录个人证据。

## 12. 参考资料

- [JLS 21 语句](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html)
- [JLS 21 switch 表达式](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html#jls-14.11)