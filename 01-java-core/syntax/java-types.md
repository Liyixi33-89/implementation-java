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

- **固定宽度与补码**：`byte`/`short`/`int`/`long` 分别为 8/16/32/64 位有符号二进制补码；默认算术运算溢出时不抛异常而直接回绕（例如 `Integer.MAX_VALUE + 1 == Integer.MIN_VALUE`）。
- **IEEE 754 浮点近似**：`float`/`double` 以二进制科学计数法存储，十进制 `0.1` 和 `0.2` 无法精确表示，直接累加会产生 `0.30000000000000004`。
- **`BigDecimal`**：由任意精度整数 `unscaledValue` 与标度 `scale`（小数位数）组成，即 $value = unscaledValue \times 10^{-scale}$。
- **标度差异**：`new BigDecimal("1.0")`（`scale=1`）与 `new BigDecimal("1.00")`（`scale=2`）数值相同但 `equals()` 为 `false`，`compareTo()` 为 `0`。
- **货币模型**：生产账务常用“最小货币单位整数 `long cents` + 币种 `Currency`”或受控 `BigDecimal` + 统一 `RoundingMode`。

## 4. 底层原理

`new BigDecimal(double)` 会把二进制 `double` 内部真实存储的精确近似值（如 `0.100000000000000005551115...`）原样转为十进制，导致精度污染；而 `new BigDecimal(String)` 或 `BigDecimal.valueOf(double)`（内部先走 `Double.toString` 最短十进制表示）则能构造预期字面值。`BigDecimal` 本身是不可变对象，每次 `add`/`multiply`/`setScale` 都会返回新实例；如果除法遇到无限循环小数（如 `1 / 3`）而未指定 `scale` 和 `RoundingMode`，会直接抛出 `ArithmeticException: Non-terminating decimal expansion`。整型防护上，`Math.addExact` 与 `Math.multiplyExact` 在高位发生符号/进位溢出时立即抛出 `ArithmeticException`，防止金额或数量“正数乘出负数”绕过校验。

## 5. 执行流程

1. 入口接收原始参数（字符串或整型），先做空值、正数与上下界校验（防止超长小数或超大数量触发巨大 `BigDecimal` 运算耗时）。
2. 使用 `BigDecimal(String)` 或 `long` 分（cents）构造；校验币种一致。
3. 数量乘法与累加优先用 `Math.multiplyExact`/`addExact` 或 `BigDecimal` 精确运算，**保留中间精度**不在每步过早截断。
4. 在最终结算/落账边界按明确业务政策调用 `setScale(2, RoundingMode.HALF_UP)`（或银行家舍入 `HALF_EVEN`）；输出并记录。

## 6. 代码示例

[NumericDemo.java](../examples/NumericDemo.java)：演示 `0.1 + 0.2` 浮点误差、`new BigDecimal(0.1)` 与 `new BigDecimal("0.1")` 差异、`equals` 与 `compareTo` 区别、`Math.multiplyExact` 溢出拦截以及半入舍入边界。

```powershell
java 01-java-core/examples/NumericDemo.java
```

期望全部显式断言通过并输出 `PASS NumericDemo`。源码在统一检查中编译运行；完整记录见 [验证记录](../../08-engineering/code-review/initial-validation.md)，不等于学习者个人验收。

## 7. 实战练习

实现订单金额计算器 `calculateTotal(BigDecimal unitPrice, int quantity, BigDecimal discount)`：
- 约束：`unitPrice >= 0`、`quantity` 在 `1..1000`、`discount >= 0` 且 `discount <= unitPrice * quantity`；
- 最终按 `RoundingMode.HALF_UP` 保留 2 位小数；
- 必须先写测试用例覆盖：合法小数（`19.99 * 3`）、负单价/零数量、优惠超总额、`Integer.MAX_VALUE` 级别数量溢出、以及 `0.005` 半分进位边界。

## 8. 常见问题

- **`int` 相乘溢出成负数**：`100_000 * 30_000` 得到负数却未报错，价格计算应直接用 `long` + `Math.multiplyExact` 或 `BigDecimal`。
- **把 `BigDecimal` 当 `HashMap`/`HashSet` 键**：因为 `"1.0".equals("1.00")` 为 `false` 且两者 `hashCode` 不同，放入集合会算作两个不同键（应先 `stripTrailingZeros()` 或转标准 `scale`）。
- **忘记接收返回值**：`total.add(fee)` 后未重新赋值，因为 `BigDecimal` 不可变，原对象不会变化。
- **`ROUND_HALF_UP` 过时常量**：JDK 9+ 弃用 `BigDecimal.ROUND_*` 整型常量，统一改用 `RoundingMode` 枚举。

## 9. 性能与风险

`BigDecimal` 在精度控制在常规范围（≤34 位，如 Decimal128）时基于 `long` 紧凑运算；但若直接允许用户传 `1e1000000` 做幂运算或无限位小数会引起 CPU 与内存急剧膨胀，必须在入口限制小数位数与数值上界。分场景选择 `long cents`（纯整数单价与总价）或 `BigDecimal`（含折扣率、税率、汇率换算）。

## 10. 面试问题

1. 为什么不能用 `double` 或 `new BigDecimal(0.1)` 表示金额？
   - 答题要点：IEEE 754 二进制表示 `0.1` 的近似误差会被 `new BigDecimal(double)` 忠实保留；应使用 `BigDecimal(String)`、`BigDecimal.valueOf` 或整数最小货币单位（分）。
2. `BigDecimal` 的 `equals` 和 `compareTo` 有何不同？放在 `TreeSet` 与 `HashSet` 里分别怎样？
   - 答题要点：`equals` 同时比数值与 `scale`，`compareTo` 只比数值大小；`TreeSet` 按 `compareTo` 判重而 `HashSet` 按 `equals`/`hashCode` 判重，导致 `"1.0"` 与 `"1.00"` 在两种集合中表现不一致。
3. 如果优惠金额大于订单原价，系统该怎么处理？
   - 答题要点：不可静默算出负应付金额；按业务契约区分“校验报错拒绝（400/422）”还是“封顶归零”。

## 11. 验收标准

示例 `NumericDemo.java` 通过；独立完成练习的五类边界测试；能在不看资料情况下讲清构造、溢出拦截、比较差异与舍入时机。完成证据后方可更新个人进度。

## 12. 参考资料

- [JDK 21 BigDecimal](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/math/BigDecimal.html)
- [JLS 21 类型、值与变量](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html)
