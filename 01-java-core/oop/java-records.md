---
title: 不可变对象与 record
id: java-records
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-equality"]
tags: ["Java", "record", "不可变"]
estimated_hours: 2
---

# 不可变对象与 record

## 1. 学习目标

能用 `record`（JDK 16+ 标准）简洁声明值对象与 DTO；掌握紧凑构造器（Compact Constructor）的参数校验与防御性拷贝技巧；识别“浅不可变”陷阱并在接口与集合边界妥善隔离可变组件。

## 2. 前置知识

`java-equality`：[equals 与 hashCode 契约](java-equality.md)。需要清楚值相等与不可变键在哈希集合中的作用。

## 3. 核心概念

- **`record` 语义**：一种专门承载不可变透明数据的受限类，编译器自动生成 `private final` 字段、规范构造器、与组件同名的访问器、`equals`、`hashCode` 与 `toString`。
- **紧凑构造器**：不写圆括号参数列表直接写 `public MyRecord { ... }`，在字段赋值前统一做非空校验、裁剪标准化和 `List.copyOf` 防御性拷贝。
- **浅不可变（Shallow Immutability）**：`record` 仅保证引用本身（组件字段）为 `final`，不自动深拷贝组件内部的可变对象（如 `ArrayList`、`Date`、`byte[]`）。

## 4. 底层原理

`javac` 将 `record` 编译为继承 `java.lang.Record` 的 `final` 类，因此它**不能再继承其他类，也不能被子类继承**，但可以实现接口、定义静态工厂或实例计算方法。其自动生成的 `equals`/`hashCode`/`toString` 在字节码中并非手写冗长代码，而是通过 `invokedynamic` 委派给 `ObjectMethods.bootstrap`，由运行时绑定字段句柄完成比对。需要注意：如果组件类型包含数组（例如 `byte[]`），默认生成的 `equals` 与 `hashCode` 对数组组件执行**引用比较**（即只比地址不比内容），这类场景必须手动重写 `equals`/`hashCode` 并使用 `Arrays.equals` 与防御拷贝；而序列化时 `record` 直接走规范构造器反序列化重建（绕过传统普通类跳过构造器直接反射赋字段的安全漏洞），因此紧凑构造器的校验在反序列化时同样生效。

## 5. 执行流程

1. 接收构造参数 → 进入紧凑构造器。
2. 对数值与字符串做守卫校验、去空白或默认归一化；对集合组件执行 `List.copyOf(items)`（同时完成非 null 校验与不可变快照）。
3. 参数自动赋值给 `private final` 组件字段（构造器结束）。
4. 对外提供只读访问器，安全参与 `HashMap`/`HashSet` 或跨线程只读共享。

## 6. 代码示例

[RecordDemo.java](../examples/RecordDemo.java)：演示紧凑构造器前置校验、`List.copyOf` 防御性拷贝、以及未做防御拷贝导致浅不可变失效的反例。

```powershell
java 01-java-core/examples/RecordDemo.java
```

期望输出 `PASS RecordDemo`。

## 7. 实战练习

设计不可变订单行 `OrderItem(String sku, int quantity, long unitPriceCents, List<String> tags)`：
- 紧凑构造器约束：`sku` 非空、`quantity > 0`、`unitPriceCents >= 0`、`tags` 允许为空列表但不得为 `null`（若允许传入 `null` 需规范化为 `List.of()` 并做 `List.copyOf`）；
- 测试“先构造 `OrderItem`，随后向外部原列表 `add` 新元素”后，`item.tags()` 内容保持不变，且尝试 `item.tags().add(...)` 抛出 `UnsupportedOperationException`。

## 8. 常见问题

- **直接保存外部传入的可变 `List`**：调用方后续修改原列表会同步改变 `record` 的 `equals` 与 `hashCode`，破坏哈希容器契约。
- **包含数组或 `Map` 未做防修改处理**：外部持有原数组引用或未用 `Map.copyOf` 包装都会让状态泄露。
- **试图给 `record` 加非静态可变实例字段**：语法直接报错，`record` 状态只能全部来自声明头部组件；需要生命周期内状态变迁（如 `WAIT_PAY -> PAID`）的聚合实体应使用普通类或配合返回新值对象。
- **直接拿 `record` 当 JPA/Hibernate 持久化实体**：JPA 规范要求实体具备无参构造器、非 `final` 类及可延迟代理/脏检查字段，这与 `record` 设计相悖（但非常适合做 CQRS 查询投影 DTO 或 MyBatis 不可变映射）。

## 9. 性能与风险

`record` 对象与等价手写 `final` 类运行时内存布局相同，无额外开销；在接口请求 DTO、配置快照、领域事件（如 `OrderCreated`）及组合复合键中使用可显著减少样板代码与人为漏写 `equals` 字段的缺陷。若组件为极大集合，`List.copyOf` 会产生 $O(N)$ 复制开销（但如果源列表本身已由 `List.of`/`List.copyOf` 创建，JDK 内部会直接返回原不可变引用，零拷贝）。

## 10. 面试问题

1. `record` 与普通 `class` 的本质区别有哪些？
   - 答题要点：隐式 `final`、默认继承 `java.lang.Record` 不可再 `extends`、禁止额外可变实例字段、自动生成紧凑构造与 `ObjectMethods` 契约、反序列化强走规范构造器。
2. 为什么说 `record` 是浅不可变而不是深度不可变？怎么彻底守住不变性？
   - 答题要点：`final` 只锁定引用不锁定引用指向的可变对象；需在紧凑构造器对集合用 `List.copyOf`/`Map.copyOf`、对数组使用 `clone()`、对嵌套对象同样选用不可变类型。
3. 业务开发里什么场景适合用 `record`，什么场景不适合？
   - 答题要点：适合 DTO、API 响应、事件消息、值对象与复合键；不适合需要状态可变演化的领域聚合实体、需要无参构造/代理增强的 JPA Entity。

## 11. 验收标准

示例 `RecordDemo.java` 通过；独立练习通过防御性拷贝与不可修改异常断言；能准确区分浅不可变与深不可变边界。

## 12. 参考资料

- [JDK 21 java.lang.Record](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Record.html)
- [JLS 21 Record Classes](https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html#jls-8.10)
