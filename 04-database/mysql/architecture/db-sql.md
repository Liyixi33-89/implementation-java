---
title: SQL 与关系建模
id: db-sql
category: database
level: foundation
content_status: reviewed
verification: verified
priority: high
prerequisites: []
tags: ["SQL", "MySQL", "Modeling"]
estimated_hours: 4
---

# SQL 与关系建模

## 1. 学习目标

设计用户/订单关系表并正确使用主键、唯一约束、外键、JOIN、聚合与分页；说明为什么约束要放在数据库而不是只靠应用代码；能写稳定的分页查询。

## 2. 前置知识

无前置主题 ID。需要会基本集合与 Java 对象（`java-map` 可选）。

## 3. 核心概念

- **主键**：唯一标识一行（推荐自增 `BIGINT`）。
- **唯一约束**：业务唯一性（username、order_no、`(user_id, request_id)`）。
- **外键**：保证引用完整性（orders.user_id → users.id）。
- **JOIN**：按关联键合并行；注意一对多会放大行数。
- **聚合**：`COUNT/SUM` 配合 `GROUP BY`。
- **分页**：`ORDER BY` 稳定排序 + `LIMIT offset, size`；`size` 设上限。

## 4. 底层原理

关系模型通过键与约束保证数据一致性：唯一约束是并发下的最终防线（应用层"先查再插"有竞态）。JOIN 的执行计划依赖索引：关联列没索引会退化为嵌套循环扫描。分页 `LIMIT offset` 在 offset 很大时要扫描并丢弃前面行（深分页问题，见 `mysql-optimize`）。聚合与分组会改变行数，不能把明细字段直接混进 `GROUP BY` 结果。

## 5. 执行流程

写 DDL（表、主键、唯一、外键、索引）→ 插入校验（约束拒绝非法数据）→ 查询（JOIN 关联用户与订单）→ 聚合（按用户汇总）→ 分页（稳定排序 + 边界）。

## 6. 代码示例

[SqlDemo.java](../examples/SqlDemo.java)：主键自增、唯一约束（username、order_no、`(user_id, request_id)`）、外键校验、按用户查订单与聚合、稳定分页与 `size` 上限。

```powershell
java 04-database/mysql/examples/SqlDemo.java
```

期望 `PASS SqlDemo`。示例用内存结构模拟关系语义，未连接真实 MySQL。

## 7. 实战练习

设计 `users`、`orders`、`order_items` 三张表：
1. 写出 DDL：主键、唯一约束（username、order_no）、外键、必要索引；
2. 写"查询某用户最近 20 单"的 SQL（稳定排序）；
3. 写"按状态统计每用户下单数"的 SQL；
4. 说明为什么 `(user_id, request_id)` 要建唯一约束；
5. 插入重复 username、order_no、不存在 user_id 的订单，验证都被拒绝。

## 8. 常见问题

- 只在应用层判重，不加唯一约束——并发下仍会重复。
- 分页没有 `ORDER BY`，结果顺序不稳定。
- 一对多 JOIN 后直接 `SUM` 金额导致重复累加。
- 用 `SELECT *` 掩盖字段变化与性能问题。
- 外键缺失导致孤儿数据（用户删了订单还在）。

## 9. 性能与风险

唯一约束是写放大（插入时查索引），但换来正确性，值得。JOIN 列要有索引；大表分页避免深 offset；`COUNT(*)` 在大表上有成本。安全：SQL 拼字符串会注入，参数化见 `db-jdbc`；金额用 `DECIMAL` 不用浮点。

## 10. 面试问题

1. 主键、唯一索引、普通索引的区别？答：主键非空唯一且聚簇；唯一索引可空但唯一；普通索引不保证唯一。
2. 为什么唯一约束不能只靠代码判断？答：并发竞态。
3. 分页如何稳定？答：`ORDER BY` 唯一列 + `LIMIT`。
4. JOIN 之后 SUM 为什么会翻倍？答：一对多放大行数。
5. 外键该不该建？答：强一致优先建；高性能场景要说明取舍。

## 11. 验收标准

示例通过；独立练习的 DDL、聚合与分页 SQL 正确；能解释约束与并发的关系。

## 12. 参考资料

- [MySQL 8.0 参考手册：CREATE TABLE](https://dev.mysql.com/doc/refman/8.0/en/create-table.html)
- [MySQL 8.0 参考手册：JOIN](https://dev.mysql.com/doc/refman/8.0/en/join.html)