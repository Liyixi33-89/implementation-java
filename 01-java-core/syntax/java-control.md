---
title: 控制流与方法
id: java-control
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-types"]
tags: ["Java", "控制流", "参数校验"]
estimated_hours: 2
---

# 控制流与方法

## 1. 学习目标

能把业务规则写成“先守卫校验、再执行核心逻辑、异常立即退出”的平铺方法；掌握 JDK 21 `switch` 表达式与穷尽性检查；能正确设置循环初始、终止条件与步进边界，避免越界与溢出死循环。

## 2. 前置知识

`java-types`：[类型、数值与转换](java-types.md)。需要会判断整型溢出与十进制运算边界。

## 3. 核心概念

- **守卫条件（Guard Clause）**：在方法入口集中拒绝 `null`、空集合、非法状态与越界数值，保持主流程缩进平铺。
- **表达式 `switch`**：JDK 14+ 成为标准，用 `->` 返回值，无隐式穿透（fallthrough），配合枚举时编译器强制穷尽检查。
- **循环三要素与不变量**：初值、终止条件、步进方向必须保持单调逼近终止条件；破坏任一项都可能造成死循环或漏处理末项。
- **方法契约**：清晰定义前置条件（接受什么输入）、后置条件（返回什么承诺）和异常语义（失败抛什么错）。

## 4. 底层原理

`if` 和简单比较在字节码层面编译为条件跳转指令（`ifeq`/`if_icmplt` 等）；`switch` 依据分支值密集度由 `javac` 选择 `tableswitch`（连续整数 $O(1)$ 查表）或 `lookupswitch`（稀疏整数二分查找），而字符串 `switch` 会先按 `hashCode()` 分支再逐一调用 `String.equals` 防止哈希冲突误命中。循环本质是条件跳转加向后回边跳转；若使用 `for (int i = 0; i <= Integer.MAX_VALUE; i += step)`，一旦 `i` 跨越上限发生整型静默回绕变为负数，`i <= Integer.MAX_VALUE` 恒成立从而死循环。另外，与 `switch` 语句不同，表达式 `switch` 要求覆盖所有可能分支（尤其是枚举全覆盖），这样以后新增枚举值时编译器能立即报警而非静默走入错误分支。

## 5. 执行流程

```mermaid
flowchart TD
    A[方法入口] --> B{参数为 null / 越界?}
    B -->|是| R[立即抛出 IllegalArgumentException 或返回明确失败]
    B -->|否| C{状态/业务前置满足?}
    C -->|否| R
    C -->|是| D[执行计算或 switch 分派]
    D --> E[校验后置不变量并返回结果]
```

## 6. 代码示例

[ControlFlowDemo.java](../examples/ControlFlowDemo.java)：演示守卫条件、`switch` 表达式无穿透、循环终止不变量与溢出/非法参数拒绝。

```powershell
java 01-java-core/examples/ControlFlowDemo.java
```

期望输出 `PASS ControlFlowDemo`。

## 7. 实战练习

实现“从 1 到 N、步长 K 求和”的方法 `sumWithStep(int n, int step)`：
- 约束：`n >= 1`、`step >= 1`；禁止发生整型溢出（发生溢出抛 `ArithmeticException`）；非法参数抛 `IllegalArgumentException`。
- 必须覆盖用例：空/负输入、`n = 0`、`step = 0`、`n = Integer.MAX_VALUE` 边界与正常序列验证。

## 8. 常见问题

- **`null` 与空集合语义混用**：方法声明不明确，同一服务里有的接口把 `null` 当空列表处理、有的直接抛 NPE。
- **用 `default` 遮盖枚举扩展**：枚举 `switch` 写了 `default` 后，将来新增一个订单状态编译器不会报错，导致新状态静默走入兜底分支。
- **循环内直接用 `i <= list.size() - 1` 或无符号混淆**：边界差 1（off-by-one）以及 `int` 步进跨 `MAX_VALUE` 回绕。
- **分支里嵌套 4~5 层 `if-else`**：阅读者必须记住所有外层条件才能理解核心逻辑，维护成本高。

## 9. 性能与风险

入口守卫越早拦截无效输入，越能避免无意义的对象分配、循环计算和下游 I/O 调用；循环内部应避免重复拼接字符串或创建大集合。切忌用吞掉异常的 `catch` 或静默返回默认值掩盖非法参数，应在边界处快速失败（Fail-Fast）。

## 10. 面试问题

1. 为什么推荐用守卫条件替换多层嵌套 `if-else`？
   - 答题要点：降低圈复杂度与认知负担，集中暴露非法路径，主逻辑直线展开便于测试和演进。
2. 当 `int` 循环上界设为 `Integer.MAX_VALUE` 时会出什么问题？
   - 答题要点：满足上界条件后再次 `i++` 或 `i += step` 会溢出回绕为负数，导致循环条件永远为真进入死循环；需改用 `long` 或用 `i < n` / 先判剩余步距。
3. 语句式 `switch` 与 JDK 21 表达式 `switch` 有哪些核心差异？
   - 答题要点：表达式可直接返回值、`->` 箭头写法消除 `break` 遗漏造成的穿透 bug、编译期强制穷尽性检查（对枚举和 `sealed` 类型尤为有用）。

## 11. 验收标准

示例 `ControlFlowDemo.java` 通过；独立练习的四个边界用例全部覆盖；能解释 `switch` 底层实现及溢出导致死循环的原因。

## 12. 参考资料

- [JLS 21 语句与块](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html)
- [JLS 21 switch 表达式](https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html#jls-14.11)
