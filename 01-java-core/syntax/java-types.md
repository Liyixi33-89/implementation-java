---
title: 类型、数值与转换
id: java-types
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: []
tags: ["Java", "BigDecimal"]
estimated_hours: 2
---

# 类型、数值与转换

## 1. 学习目标

能识别基本整型静默溢出并用 `Math.*Exact` 拦截；掌握 `BigDecimal` 精确构造、数值与精度比较（`compareTo` vs `equals`）、舍入策略（`RoundingMode`）的选用；能在接口与领域边界显式拒绝负金额、零数量与跨币种混算。

## 2. 前置知识

无前置 ID；只需配置好 JDK 21 并能编译运行源文件。示例总览见 [实践入口](../examples/README.md)。

## 3. 核心概念

- **固定宽度与补码**：`byte`/`short`/`int`/`long` 分别为 8/16/32/64 位有符号二进制补码。普通 `int`/`long` 加乘越界会回绕；`byte`/`short` 参与算术通常先提升为 `int`。
- **IEEE 754 浮点近似**：`float`/`double` 用二进制表示数值，`0.1` 和 `0.2` 无法精确表示；`0.1 + 0.2` 的 `double` 结果打印为 `0.30000000000000004`。
- **`BigDecimal`**：由任意精度整数 `unscaledValue` 和标度 `scale` 表示，$value = unscaledValue \times 10^{-scale}$。标度可以为负，例如 `1E+3` 的 `scale` 为 `-3`。
- **标度差异**：`new BigDecimal("1.0")` 与 `new BigDecimal("1.00")` 数值相同但标度不同，`equals` 返回 `false`，`compareTo` 返回 `0`。
- **货币模型**：可用整数最小货币单位或受控的 `BigDecimal`；两者都要明确币种、精度和舍入规则。

## 4. 底层原理

`new BigDecimal(double)` 会精确保存传入的二进制浮点近似值，而不是还原原始十进制输入。优先从原始字符串或整数单位构造。`BigDecimal.valueOf(double)` 使用 `Double.toString` 的十进制表示，所以 `valueOf(0.1)` 等于 `new BigDecimal("0.1")`，但 `valueOf(0.1 + 0.2)` 不会消除已经发生的浮点误差。

`BigDecimal` 不可变，运算要使用返回值；要求精确的 `divide(divisor)` 遇到非终止小数（如 `1 / 3`）会抛 `ArithmeticException`，要按业务选择标度和舍入方式。`long total = price * quantity` 不会把两个 `int` 的乘法自动拓宽：先乘再赋值，可能先回绕。应先拓宽操作数，或用 `Math.multiplyExact`/`Math.addExact` 检查整数范围。

## 5. 执行流程

1. 接收原始字符串或整型，先做非空、格式和业务范围校验，避免不受控的精度或标度。
2. 从原始十进制字符串或整数最小货币单位构造金额；校验币种一致。
3. 乘法与累加用 `BigDecimal` 或 `Math.multiplyExact`/`addExact`，保留中间精度。
4. 在业务规定的边界按币种与结算规则舍入。例如本题采用 `setScale(2, RoundingMode.HALF_UP)`，不是所有币种都保留两位。

## 6. 代码示例

[NumericDemo.java](../examples/NumericDemo.java) 断言浮点与十进制求和结果不同、三种金额构造方式的边界、`equals` 与 `compareTo` 的差异、半入舍入，以及 `addExact`/`multiplyExact` 的溢出拦截。

```powershell
java 01-java-core/examples/NumericDemo.java
```

期望输出 `PASS NumericDemo`。源码在统一检查中编译运行；记录见 [验证记录](../../08-engineering/code-review/initial-validation.md)，不等于学习者个人验收。

## 7. 实战练习

实现订单金额计算器 `calculateTotal(BigDecimal unitPrice, int quantity, BigDecimal discount)`：
- 约束：`unitPrice >= 0`、`quantity` 在 `1..1000`、`discount >= 0` 且 `discount <= unitPrice * quantity`；
- 最终按 `RoundingMode.HALF_UP` 保留 2 位小数；
- 覆盖合法小数（`19.99 * 3`）、负单价/零数量、优惠超总额、`Integer.MAX_VALUE` 数量应在计算前被拒绝，以及 `0.005` 半分进位边界。

## 8. 常见问题

- **`int` 相乘溢出**：`100_000 * 30_000` 会回绕为负数；改用 `Math.multiplyExact(100_000L, 30_000L)` 可在 `long` 范围内正确计算。
- **把 `BigDecimal` 当 `HashMap`/`HashSet` 键**：`new BigDecimal("1.0").equals(new BigDecimal("1.00"))` 为 `false`，所以是两个键。若业务按数值去重，应统一标度策略或规范化后再入集合。
- **忘记接收返回值**：`total.add(fee)` 不修改原值，应显式使用返回结果。
- **旧舍入常量**：优先用 `RoundingMode` 枚举，不使用已弃用的 `BigDecimal.ROUND_*`。

## 9. 性能与风险

OpenJDK 21 可对能用紧凑 `long` 表示的未标度整数走紧凑路径，否则使用 `BigInteger`。DECIMAL128 的 34 位是 `MathContext` 的舍入精度，不是 `long` 存储范围。应限制输入长度、标度、精度与金额上限；位数或标度差异很大时，某些运算可能放大内存和计算成本。纯整数单位计价可用检查溢出的 `long`，需要税率、折扣或汇率时再选择有明确舍入契约的 `BigDecimal`。

## 10. 面试问题

1. 为什么不能用 `double` 或 `new BigDecimal(0.1)` 表示金额？
   - 答题要点：二进制浮点近似会被 `new BigDecimal(double)` 保留，`valueOf` 不能纠正先前计算的误差；优先保留原始十进制字符串或整数最小货币单位。
2. `BigDecimal` 的 `equals` 和 `compareTo` 有何不同？放在 `TreeSet` 与 `HashSet` 里分别怎样？
   - 答题要点：`equals` 同时比数值与 `scale`，`compareTo` 只比数值大小；`TreeSet` 按 `compareTo` 判重而 `HashSet` 按 `equals`/`hashCode` 判重，导致 `"1.0"` 与 `"1.00"` 在两种集合中表现不一致。
3. 如果优惠金额大于订单原价，系统该怎么处理？
   - 答题要点：不可静默算出负应付金额；按业务契约区分“校验报错拒绝（400/422）”还是“封顶归零”。

## 11. 验收标准

示例 `NumericDemo.java` 通过；独立完成练习的五类边界测试；能在不看资料情况下讲清构造、溢出拦截、比较差异与舍入时机。完成证据后方可更新个人进度。

## 12. 参考资料

- [JDK 21 BigDecimal](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/math/BigDecimal.html)
- [JLS 21 类型、值与变量](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html)
