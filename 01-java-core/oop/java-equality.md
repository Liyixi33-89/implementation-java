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

按业务身份定义相等，保证相等对象哈希一致，避免可变键导致 Map/Set 查询失效。

## 2. 前置知识

`java-oop`：[OOP 索引](README.md)，包含封装、接口、多态。正文尚 planned 时先做基础诊断，不默认为已经掌握。

## 3. 核心概念

引用相等 `==` 与业务相等 `equals` 不同；哈希冲突表示散列相同，不表示对象相等。自反、对称、传递、一致与对 null 返回 false 构成 equals 契约。

## 4. 底层原理

HashMap 用 hash 缩小查找范围，再通过身份/equals 判断匹配。重写 equals 必须同步 hashCode；不同对象可以同哈希，相等对象必须同哈希。可变键放入后改变参与哈希的字段，原桶位置与新哈希不一致，可能再也查不到。

record 默认按组件产生 equals/hashCode，但组件若引用可变对象，record 不是深不可变。

## 5. 执行流程

插入键 → 计算散列/桶 → 同桶比较 equals → 更新或新增；查询重复此路径。键字段改变后查找路径可能变化，因此业务键应不可变。

## 6. 代码示例

[EqualityDemo.java](../examples/EqualityDemo.java) 使用 record 与故意可变键，对比正常去重、查询失效和哈希冲突。

```powershell
java 01-java-core/examples/EqualityDemo.java
```

预期显式断言全部通过；故意错误只作为可控反例，不复制到业务代码。

## 7. 实战练习

设计 `UserKey(tenantId, userId)`，验证同用户不同租户不相等、同键重复插入只保留一项、相等键 hash 一致。扩展：解释业务键与数据库物理主键如何选择。

## 8. 常见问题

- 只比较哈希值是不正确的去重。
- 继承层级的 equals 可能破坏对称性，值对象优先 final/record 或组合。
- 哈希容器不会替你检测或修复可变键。

## 9. 性能与风险

较差 hash 导致桶冲突增加；不通过“永远返回同一 hash”规避实现。不要凭单次耗时给性能结论；业务键不应含密码等敏感字段。

## 10. 面试问题

为什么相等对象必须同 hash？为什么同 hash 不保证相等？record 是否深不可变？回答需包含查找路径与可变引用。

## 11. 验收标准

独立完成 UserKey 及四种边界测试；能解释可变键反例；不照抄示例也能正确实现。个人 completed 需要 L3 与证据。

## 12. 参考资料

- [JDK 21 Object](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Object.html)
- [JDK 21 Map](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.html)
