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

识别整型溢出、正确构造与比较金额、在 API 边界拒绝非法数量，不把基本类型会写等同于业务正确。

## 2. 前置知识

无前置 ID；能运行 JDK 21 源文件即可。示例命令在 [实践入口](../examples/README.md)。

## 3. 核心概念

整型为固定宽度、有符号补码；`int` 运算溢出通常不会自动报错。`BigDecimal` 表示任意精度十进制值，包含数值与 scale。

## 4. 底层原理

`new BigDecimal(0.1)` 接收到的是二进制 double 的近似值，不是精确十进制 0.1。用字符串或 `BigDecimal.valueOf` 构造；比较数值用 `compareTo`，比较数值及 scale 用 `equals`。

货币计算需统一币种、精度及舍入政策；不是所有金额都必须先舍入，过早舍入可能累计误差。

## 5. 执行流程

原始参数 → 检查 null/数量正数 → 十进制金额构造 → 运算 → 在结算边界按政策舍入 → 输出；需要检测整型溢出时使用 `Math.addExact`/`multiplyExact`。

## 6. 代码示例

[NumericDemo.java](../examples/NumericDemo.java) 覆盖 0.1+0.2、equals/compareTo、溢出检测及舍入。

```powershell
java 01-java-core/examples/NumericDemo.java
```

期望所有显式断言通过。源码会在统一示例检查中编译运行；实际报告见 [验证记录](../../08-engineering/code-review/initial-validation.md)，不等于个人验收。

## 7. 实战练习

实现 `price × quantity - discount`：金额非负、数量大于零、优惠不得超金额；根据 HALF_UP 结算到两位。先写合法/负值/零数量/大数量/半分边界测试，再实现。

## 8. 常见问题

- `int` 相加为什么没有异常？默认运算规则不检查溢出。
- 两个数值相同的 BigDecimal 为什么 equals 不相等？scale 也参与。
- `BigDecimal` 不可变，`add` 需要接收返回值。

## 9. 性能与风险

大精度数值占更多 CPU/内存；限制 API 数量、金额长度与精度。不能仅换成 BigDecimal 就认为币种、税率与舍入策略正确。

## 10. 面试问题

1. 为什么不直接用 double 算钱？答题包含二进制近似和结算边界。
2. 比较金额如何选 equals/compareTo？答题包含 scale。
3. 优惠超订单金额如何处理？明确业务拒绝或下限政策，不能静默制造负金额。

## 11. 验收标准

示例通过；独立完成练习与五类边界；讲清构造/比较/舍入的区别。达 L3 才能依据真实证据修改个人进度。

## 12. 参考资料

- [JDK 21 BigDecimal](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/math/BigDecimal.html)
- [JLS 21 类型与值](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html)
