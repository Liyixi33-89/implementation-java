---
title: 封装、继承与多态
id: java-oop
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-control"]
tags: ["Java", "OOP", "接口"]
estimated_hours: 3
---

# 封装、继承与多态

## 1. 学习目标

能通过面向接口编程将“业务编排流程”与“可替换实现细节”解耦；解释封装所保护的业务不变量；判断何时优先采用组合而非继承；准确说清 JVM 虚方法分派与字段静态绑定的差异。

## 2. 前置知识

`java-control`：[控制流与方法](../syntax/java-control.md)。

## 3. 核心概念

- **封装（Encapsulation）**：隐藏可变状态与内部数据结构，仅通过受控方法暴露操作，确保对象在任何时刻不破坏业务不变量（如库存不为负、订单总价与明细一致）。
- **继承（Inheritance）**：通过 `extends` 复用父类实现，属于“白盒复用”，子类与父类耦合紧密。
- **多态（Polymorphism）**：调用方持有父类型或接口引用，运行期根据实际对象类型动态绑定到对应重写方法。
- **组合（Composition）**：在类中持有协作者接口字段，将职责委托给协作者，属于“黑盒复用”，运行期可自由替换实现。
- **模板方法（Template Method）**：在抽象父类定义不可变的算法骨架（常标记 `final`），仅留出钩子/抽象步骤供子类填充。

## 4. 底层原理

在字节码与 JVM 层面，实例方法调用编译为 `invokevirtual`（对类）或 `invokeinterface`（对接口），运行期 JVM 依据对象头指向的类元数据中的虚方法表（vtable / itable）查找实际目标方法并执行动态分派；现代 JIT 编译器（如 C2）还会针对单态/双态调用点做去虚化内联，消除分派开销。但以下三类成员**不参与多态**：`static` 方法（`invokestatic` 静态绑定到引用声明类型）、`private` 方法以及 `final` 方法；更重要的是**字段访问也是静态绑定的**（`getfield` 绑定声明类型），即 `Parent p = new Child();` 时，读取 `p.value` 取的是父类声明的字段而不是子类同名隐藏字段。同时，若允许任意类无限继承父类（脆弱基类问题），父类一次内部重构（如把 `addAll` 从内部调 `add` 改为直接拷贝）就可能击穿子类的计数或校验不变量。

## 5. 执行流程

```mermaid
flowchart LR
    A[CheckoutService 业务编排] -->|构造注入接口| B[PaymentChannel]
    B --> C[AlipayChannel]
    B --> D[WechatPayChannel]
    B --> E[StubMockChannel 测试替身]
```

## 6. 代码示例

[OopDemo.java](../examples/OopDemo.java)：演示接口隔离支付渠道、多态替换免改业务编排、以及模板方法约束流程骨架。

```powershell
java 01-java-core/examples/OopDemo.java
```

期望输出 `PASS OopDemo`。

## 7. 实战练习

设计“订单优惠计算引擎”：
- 定义 `DiscountPolicy` 接口，至少实现三种策略：满减、折扣比例、无优惠；
- `PriceCalculator` 只通过构造器注入接口依赖，不得出现 `if (type == ...)` 或 `instanceof` 分支；
- 要求在新增第四种优惠（如新客立减）时完全不修改 `PriceCalculator` 源码，且非法金额（负数或折后为负）一律抛出异常；给出回归测试证明既有策略行为不受影响。

## 8. 常见问题

- **拿 `instanceof` + 强转代替多态**：每加一个渠道或策略都要回改所有调用分支，直接违反开闭原则。
- **滥用继承只为复用代码**：例如让 `Stack extends Vector` 或 `InstrumentedHashSet extends HashSet`，既暴露了父类无关方法，又容易受父类内部自调用影响破坏状态。
- **父类构造器里调用可重写方法**：对象尚未初始化完成时就动态分派到子类方法，子类字段还是零值或 `null`，极易诱发隐蔽空指针。
- **把大而全的接口塞进默认方法当状态基类**：接口没有实例字段，强行把状态放进静态变量或全局 Map 会引入并发与生命周期泄漏问题。

## 9. 性能与风险

不要因为担心“虚方法调用慢”而写出僵硬的 `instanceof` 分支——JIT 的内联缓存与类层次分析对常规多态几乎零额外开销。真正的工程风险是过深的继承树（超过 3 层即难以追踪行为来源）与胖接口（接口超过 5~7 个无关方法逼迫实现类写大量空方法或抛出 `UnsupportedOperationException`）。

## 10. 面试问题

1. 接口和抽象类在设计上如何选择？
   - 答题要点：能否多实现、是否需要共享受保护的可变状态与模板骨架、以及对未来演化的约束（接口偏向能力契约“can-do”，抽象类偏向同族骨架“is-a”）。
2. 为什么常说“组合优于继承”？
   - 答题要点：继承是白盒复用，暴露父类实现细节、受脆弱基类自调用影响、无法运行期替换且只能单继承；组合只依赖接口契约，黑盒替换安全且单元测试易于注入替身。
3. 多态在 JVM 中是如何实现的？哪些成员不会发生多态？
   - 答题要点：`invokevirtual`/`invokeinterface` 配合 vtable/itable 动态分派；`static`、`private`、`final` 方法以及**成员变量/字段**均在编译期按引用声明类型静态绑定。
4. 为什么禁止在父类构造器中调用可被子类重写的方法？
   - 答题要点：子类构造器尚未执行，子类字段尚未初始化，动态分派过去会导致读取到默认值（0/null）或破坏不变量。

## 11. 验收标准

示例 `OopDemo.java` 通过；独立练习做到新增优惠实现不改编排类；能清楚解释字段不参与多态及构造器调重写方法的隐患。

## 12. 参考资料

- [JLS 21 类与继承](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html)
- [JVMS 21 方法调用指令](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-6.html#jvms-6.5.invokevirtual)
