---
title: equals 与 hashCode 契约
id: java-equality
category: java-core
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: ["java-oop"]
tags: ["Java", "HashSet", "record"]
estimated_hours: 3
---

# equals 与 hashCode 契约

## 1. 学习目标

按业务身份正确重写 `equals` 与 `hashCode`；说清“相等必同哈希”与“同哈希未必相等”的集合查找机制；能在设计键值对象时消除继承对称性破坏和可变字段修改导致的容器失踪问题。

## 2. 前置知识

`java-oop`：[封装、继承与多态](java-oop.md)。需理解引用比较、动态分派与类边界。

## 3. 核心概念

- **引用相等 vs 业务相等**：对引用使用 `==`，判断是否指向同一对象或都是 `null`，不依赖 JVM 如何表示地址。`equals` 由类型定义逻辑身份或值相等。
- **`equals` 五大契约**：自反性（`x.equals(x)` 为真）、对称性（`x.equals(y) == y.equals(x)`）、传递性、一致性（参与比较字段不变时多次调用结果不变）、以及对 `null` 必须返回 `false`。
- **`hashCode` 核心契约**：若 `a.equals(b)` 为 `true`，则 `a.hashCode() == b.hashCode()` 必须成立；反之哈希相等（哈希冲突）并不要求 `equals` 为真。
- **可变键陷阱**：将对象放入 `HashMap`/`HashSet` 后再修改参与 `equals` 或 `hashCode` 的字段，可能让查询和删除失效。

## 4. 底层原理

OpenJDK 21 的 `HashMap` 先用哈希定位桶，再对候选节点比较保存的哈希和键（同一引用或 `equals`）；`HashSet` 用同一机制去重。若只重写 `equals`，默认的 `Object.hashCode()` 不承诺对两个不同实例按业务相等关系返回同一个哈希，`get`/`contains` 可能查不到等价键。同一个键入表后若哈希变了，查询也可能失效：即使新旧哈希碰巧仍落在同一个桶，节点保存的哈希也可能不匹配。遍历仍可能看到这条记录，但不应把遍历修补当作可变键的使用契约。

继承时，若父类只比公共字段而子类还比新增字段，`Point` 与 `ColorPoint` 的互比可能失去对称性或传递性。值对象优先用 `final`、`record` 或组合；如果确实要求同一运行时类型可比，再考虑 `getClass()`，并说明与代理/子类的边界。

## 5. 执行流程

```mermaid
flowchart TD
    A[插入/查找键 key] --> B[计算 key.hashCode 经扰动定位桶]
    B --> C{桶内节点 hash 与 equals 匹配?}
    C -->|是| D[命中: 更新或返回对应值]
    C -->|否| E[沿链表/红黑树继续或按未命中处理]
```

## 6. 代码示例

[EqualityDemo.java](../examples/EqualityDemo.java)：使用不可变 `record` 键与刻意构造的可变键，对比正常业务去重、修改字段后在 `HashSet`/`HashMap` 中查询失效以及不同对象故意同哈希冲突时的正确区分。

```powershell
java 01-java-core/examples/EqualityDemo.java
```

期望显式断言全部通过并输出 `PASS EqualityDemo`。可控反例仅用于演示失效机制，禁止写入业务代码。

## 7. 实战练习

设计多租户用户复合键 `UserKey(String tenantId, String userId)`（普通不可变 `final` 类或 `record`）：
- 验证 `(t1, u1)` 与另一个 `(t1, u1)` 在 `HashSet` 去重后仅留 1 项；`(t1, u1)` 与 `(t2, u1)` 不相等；
- 构造“同哈希不同对象”的两个模拟对象插入 `HashMap`，断言均能各自独立存取值；
- 对 `null`、非同类型对象返回 `false`；并回答业务联合键与数据库自增物理主键在索引和分表上的各自职责。

## 8. 常见问题

- **`hashCode` 使用了 `equals` 不比较的字段**：两个业务上相等的对象可能因此产生不同哈希，违反契约。反过来只哈希相等字段的子集通常仍满足契约，但可能增加碰撞。
- **直接用 `Objects.hash(a, b)` 在高频热路径每次装箱**：`Objects.hash` 是可变参数 `Object...`，每次调用会分配临时数组并装箱基本类型；高并发热路径键建议手写 `31 * result + field`。
- **拿 ORM 实体（带自增 `id` 的 JPA/MyBatis 实体）直接当 `HashSet` 键**：持久化前 `id` 为 `null`，落库回填后 `id` 改变，直接触发“放入集合后修改关键字段导致失踪”的陷阱。
- **用 `hashCode() == other.hashCode()` 代替 `equals` 做去重**：忽略 32 位哈希碰撞概率（生日悖论下几万条数据即可撞车），会错误覆盖不同业务数据。

## 9. 性能与风险

糟糕的 `hashCode`（例如永远返回常数 `1`）会让 `HashMap` 全部元素退化堆叠在同一桶中，查询从 $O(1)$ 退化为 $O(n)$ 链表或 $O(\log n)$ 红黑树；不要为了躲避冲突计算而返回常量哈希。同时业务键绝不能包含可变字段、敏感明文密码或浮点近似字段。

## 10. 面试问题

1. 为什么重写 `equals` 必须同时重写 `hashCode`？只重写其一会怎样？
   - 答题要点：散列容器先按 `hashCode` 定桶再按 `equals` 比对；只重写 `equals` 会导致相等对象分布到不同桶从而 `get` 失灵/`Set` 重复；只重写 `hashCode` 会被当成同桶两个不同对象继续共存。
2. 为什么不能用可变对象做 `HashMap` 的 key？实体类放进 `HashSet` 有什么隐藏风险？
   - 答题要点：放入后字段变动使 `hashCode` 改变，再查按新桶寻址导致既查不到也删不掉；数据库实体在保存前后主键值变化也会破坏这一不变量。
3. 继承场景下如何处理 `equals` 的对称性与传递性冲突？
   - 答题要点：值对象优先 `final` 或 `record` 禁止继承扩展关键字段；若确实有继承需求，采用组合代替继承，或明确使用 `getClass() != o.getClass()`（里氏视角下同态相等需权衡）。

## 11. 验收标准

示例 `EqualityDemo.java` 通过；独立完成 `UserKey` 及四类边界测试；能不看资料讲清可变键失踪原因与“相等必同哈希”的查找路径。

## 12. 参考资料

- [JDK 21 Object.equals / hashCode](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Object.html)
- [Effective Java Item 10 & 11: equals 与 hashCode 通用约定](https://www.oreilly.com/library/view/effective-java/9780134686097/)
