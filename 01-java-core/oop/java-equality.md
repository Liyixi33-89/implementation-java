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

- **引用相等 vs 业务相等**：`==` 比较栈上引用指向的堆地址是否同一对象；`equals` 比较逻辑业务身份或值是否相等。
- **`equals` 五大契约**：自反性（`x.equals(x)` 为真）、对称性（`x.equals(y) == y.equals(x)`）、传递性、一致性（参与比较字段不变时多次调用结果不变）、以及对 `null` 必须返回 `false`。
- **`hashCode` 核心契约**：若 `a.equals(b)` 为 `true`，则 `a.hashCode() == b.hashCode()` 必须成立；反之哈希相等（哈希冲突）并不要求 `equals` 为真。
- **可变键陷阱**：将对象放入 `HashMap`/`HashSet` 后再修改参与 `hashCode` 计算的字段，导致新哈希定位不到原存储桶。

## 4. 底层原理

`HashMap` 和 `HashSet`（底层直接包装了一个 `HashMap`）采用“先哈希分桶、后 `equals` 精确比对”的两段式查找：插入时依据键当前 `hashCode()` 经过扰动和掩码算出桶索引存入；查询时再次用当时键的 `hashCode()` 算桶位置，再遍历桶内节点先比 `hash` 后调 `equals`。如果只重写了 `equals` 而未重写 `hashCode`，继承自 `Object.hashCode()` 默认按对象地址/随机数生成不同散列值，两个逻辑相等的新建键大概率落进不同桶，导致 `get`/`contains` 返回找不到或重复存入两条相同记录。反之若把对象存入后修改其关键属性，查询按新哈希寻址找不到原桶节点，哪怕遍历整个集合也很难用常规方法定位并删除它（隐性内存泄漏）。在继承场景中，若子类增加了新属性并用 `instanceof` 重写 `equals`，很容易违反对称性或传递性（例如 `Point` 与带颜色的 `ColorPoint` 互比）；值对象应设为 `final`/`record`，或按 `getClass()` 严格限定同类比较或用组合代替继承。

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

- **IDE 自动生成时漏掉部分字段，或 `equals` 用 `a` 字段而 `hashCode` 漏了 `a`**：极易违背“相等必同哈希”契约。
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
