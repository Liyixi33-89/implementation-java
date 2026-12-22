---
title: 依赖倒置与职责划分
id: eng-solid
category: engineering
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-oop"]
tags: ["SOLID", "Design", "DIP"]
estimated_hours: 4
---

# 依赖倒置与职责划分

## 1. 学习目标

用 SOLID 五原则评判一段代码：单一职责（SRP）、开闭原则（OCP）、里氏替换（LSP）、接口隔离（ISP）、依赖倒置（DIP）；识别"上帝类"与继承陷阱（正方形不是长方形）；能把业务规则与持久化/通知/时钟等副作用拆开，通过接口注入以便测试。

## 2. 前置知识

`java-oop`：[封装继承多态](../../01-java-core/oop/java-oop.md)。

## 3. 核心概念

- **SRP 单一职责**：一个类只有一个变化原因；把领域规则、持久化、通知、日志拆开。
- **OCP 开闭原则**：对扩展开放、对修改关闭；新增行为靠新增实现（策略），不改调用方。
- **LSP 里氏替换**：子类必须能替代父类而不破坏行为；`Square extends Rectangle` 是经典反例。
- **ISP 接口隔离**：接口要小而专；客户端不依赖它不需要的方法。
- **DIP 依赖倒置**：高层模块依赖抽象，细节依赖抽象；接口在领域层，实现在基础设施层。
- **可测试性信号**：能注入内存实现/固定时钟替代数据库与真实时间，就说明依赖被正确倒置。
- **职责边界**：领域对象不带框架注解、不直接访问数据库。

## 4. 底层原理

SOLID 的本质是控制依赖方向与变化影响面：依赖抽象让替换实现成为可能（测试/多实现）；单一职责让修改只影响一个类；小接口减少实现负担与耦合。继承是白盒复用，容易破坏不变量（LSP 问题），组合 + 接口（策略/委托）更安全。DIP 让高层不直接 `new` 具体类，而通过构造器注入接口。

## 5. 执行流程

识别变化原因 → 按职责拆分 → 抽取接口（领域层定义）→ 具体实现放基础设施层 → 构造器注入 → 用例服务编排领域对象与副作用 → 用内存实现测试业务规则。

## 6. 代码示例

[SolidDemo.java](../examples/SolidDemo.java)：上帝类反例（订单/持久化/通知/日志混在一起）、拆分后服务只依赖接口（注入内存仓储与固定时钟）、非法参数在领域层拒绝、`Square extends Rectangle` 破坏 LSP、统一 `Shape` 接口正解、OCP 新增折扣策略不改调用方、ISP 分离支付与退款接口、替换实现行为可验证。

```powershell
java 08-engineering/examples/SolidDemo.java
```

期望 `PASS SolidDemo`。

## 7. 实战练习

1. 找一个同时做持久化、发通知、打日志的类，按 SRP 拆成三个职责；
2. 让用例服务依赖 `Repository`/`Notifier`/`Clock` 接口，测试时注入内存实现；
3. 构造 `Square extends Rectangle` 反例，断言行为被破坏；用 `Shape` 接口统一后修复；
4. 新增一种折扣策略（如满减）而不修改已有策略与调用方（OCP）；
5. 把支付与退款拆成两个接口，类只实现自己需要的方法（ISP）。

## 8. 常见问题

- 一个类塞了业务规则、SQL、HTTP 调用、日志（上帝类）。
- 继承复用导致子类改变父类语义（LSP）。
- 接口太胖，实现类被迫写空方法（ISP）。
- 高层直接 `new` 具体实现 → 测试要连数据库/发邮件。
- 依赖真实时钟/随机数 → 测试结果不稳定。

## 9. 性能与风险

抽象会带来少量间接层（通常可忽略），过度抽象（为每个类一个接口）增加理解成本。策略模式在热路径频繁创建对象需注意缓存。接口设计要围绕真实变化点，不要为假想的未来提前抽象。

## 10. 面试问题

1. SOLID 五个原则分别是什么？答：SRP/OCP/LSP/ISP/DIP。
2. 为什么 `Square extends Rectangle` 违反 LSP？答：设置宽高会互相影响，破坏父类不变量。
3. DIP 是什么？答：高层依赖抽象，细节实现抽象。
4. 如何判断依赖是否正确倒置？答：能否注入测试替身。
5. SRP 与"类太小"的区别？答：按变化原因划分，不是按行数。

## 11. 验收标准

示例通过；独立练习覆盖五项原则的反例与正解；能对一个真实类给出重构方案。

## 12. 参考资料

- [SOLID 原则（维基）](https://en.wikipedia.org/wiki/SOLID)
- [Clean Architecture 依赖规则](https://blog.cleancoder.com/uncle-bob/2012/08/13/the-clean-architecture.html)