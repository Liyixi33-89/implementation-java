---
title: 封装、继承与多态
id: java-oop
category: java-core
level: foundation
content_status: reviewed
verification: unverified
priority: high
prerequisites: ["java-control"]
tags: ["Java", "OOP", "接口"]
estimated_hours: 3
---

# 封装、继承与多态

## 1. 学习目标

用接口把"业务编排"与"可变实现"隔开；能判断何时用组合而不是继承；能说出封装保护的是什么不变量。

## 2. 前置知识

`java-control`：[控制流与方法](../syntax/java-control.md)。

## 3. 核心概念

- **封装**：隐藏字段与实现，只暴露维护不变量所需的方法。
- **继承**：`extends` 复用实现，但把子类绑定到父类内部细节（白盒复用）。
- **多态**：通过父类型/接口调用，运行时选择实现。
- **组合**：持有另一个对象，黑盒复用。
- **模板方法**：父类固定流程，子类只填步骤。

## 4. 底层原理

调用实例方法时，JVM 按对象实际类型做虚方法分派（vtable/itables 概念）；字段访问不是多态——通过父类型引用读字段读到的是父类声明的那个字段。`static`、`private`、`final` 方法不参与动态分派。

## 5. 执行流程

```mermaid
flowchart LR
    A[Checkout 业务编排] -->|依赖接口| B[PaymentChannel]
    B --> C[AlipayChannel]
    B --> D[MockChannel]
    B --> E[新增渠道时只加实现]
```

## 6. 代码示例

[OopDemo.java](../examples/OopDemo.java)：接口隔离支付渠道、多态替换、模板方法。

```powershell
java 01-java-core/examples/OopDemo.java
```

## 7. 实战练习

设计"订单优惠计算"：三种优惠（满减、折扣、无）实现同一接口；`PriceCalculator` 只依赖接口。要求新增一种优惠时无需修改 `PriceCalculator`；非法金额一律拒绝。写出"替换实现不改编排"的证据（比如新增一个实现类后原测试仍全绿）。

## 8. 常见问题

- 用 `instanceof` 分支替代多态，是新需求到来就要改老代码的典型信号。
- 继承父类后修改父类实现会破坏子类（脆弱基类问题），组合通常更稳。
- 字段不是多态的：`Parent p = new Child()` 读 `p.x` 拿到父类字段。
- 接口默认方法不要用来藏状态。

## 9. 性能与风险

多态调用开销在 JIT 内联后可忽略，不要为了"性能"写 `instanceof` 分支。真正的代价是可维护性：过深的继承层次、过大的接口（一个接口十个方法）会让实现方被迫写空方法。

## 10. 面试问题

1. 接口和抽象类怎么选？答题包含多重实现、状态与构造、演化成本。
2. 为什么优先组合而不是继承？答题包含封装破坏、脆弱基类、测试替换。
3. 多态在 JVM 上如何实现？答题包含动态分派、静态/私有/final 不参与。
4. 模板方法解决了什么？答题包含流程固定、步骤变化、钩子方法。

## 11. 验收标准

示例通过；独立练习能做到新增实现不改编排；能解释字段不多态。证据含新增实现后的回归结果。

## 12. 参考资料

- [JLS 21 继承与接口](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html)
- [JDK 21 接口文档](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Override.html)