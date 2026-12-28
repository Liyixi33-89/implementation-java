---
title: B+Tree 与执行计划
id: mysql-index
category: database
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["db-sql"]
tags: ["MySQL", "Index", "EXPLAIN"]
estimated_hours: 4
---

# B+Tree 与执行计划

## 1. 学习目标

解释 B+Tree 索引结构、聚簇与二级索引、覆盖索引与回表；正确应用联合索引的最左前缀；能列出常见索引失效场景；会读 `EXPLAIN` 的 `type/key/rows/Extra`。

## 2. 前置知识

`db-sql`：[SQL 与关系建模](../architecture/db-sql.md)。

## 3. 核心概念

- **B+Tree**：多路平衡树，叶子节点存数据并相连；树高 3-4 层可存千万行。
- **聚簇索引**：InnoDB 主键索引，叶子存整行；**二级索引**叶子存主键值，需要**回表**。
- **覆盖索引**：查询列都在索引中，无需回表（`Extra: Using index`）。
- **联合索引最左前缀**：`(a,b,c)` 可支持 `a`、`a,b`、`a,b,c`，不支持 `b`、`b,c`。
- **索引失效**：函数包裹列、隐式类型转换、前导模糊 `%x`、`OR` 连接非索引列、不满足最左前缀。

## 4. 底层原理

InnoDB 页默认 16KB；B+Tree 内部节点存索引键与子页指针，叶子节点存行（聚簇）或主键（二级）。查询从根页二分定位到叶子，再按主键回表读聚簇索引。联合索引按列顺序排序，所以从第一列开始匹配才能用上后续列；**范围查询之后的列不能用于「索引定位」（不能再做有序范围/等值定位），但仍可能有别的用途**——索引条件下推（ICP，`Using index condition`）可以在存储引擎层先过滤，`EXPLAIN` 的 `key_len`/`Extra` 能看出来；排序是否能用索引还要看范围列是否在同一索引、`ORDER BY` 方向与 `Using filesort` 是否出现。`EXPLAIN` 的 `type` 从好到坏：`system > const > eq_ref > ref > range > index > ALL`。

## 5. 执行流程

SQL → 优化器选索引 → 从 B+Tree 根定位 → 叶子取主键/行 → 若覆盖索引直接返回，否则回表 → 过滤排序分页。

## 6. 代码示例

[IndexDemo.java](../examples/IndexDemo.java)：有序索引的等值/范围查找、联合索引最左前缀判定、覆盖索引与回表、索引失效场景清单。

```powershell
java 04-database/mysql/examples/IndexDemo.java
```

期望 `PASS IndexDemo`。示例用有序数组模拟索引语义，未连接真实 MySQL。

## 7. 实战练习

1. 给 `orders(user_id, status, created_at)` 建联合索引，列出哪些查询能用上；
2. 写出 5 种索引失效的 SQL 并给出修正版；
3. 用 `EXPLAIN` 解释 `Using index`（覆盖）与 `Using where` 的区别（在真实库或文档中说明）；
4. 说明深分页为什么慢以及两种改写（见 `mysql-optimize`）；
5. 估算一张 1000 万行表的三层 B+Tree 能存多少行（说明页大小与指针宽度假设）。

## 8. 常见问题

- 联合索引顺序与查询条件顺序无关，但与列顺序有关（`WHERE a=1 AND b=2` 可用 `(a,b)`）。
- 隐式类型转换让索引失效：`phone` 是 varchar，`WHERE phone = 138...` 传了数字。
- `LIKE '%abc'` 无法用索引；`LIKE 'abc%'` 可以。
- 索引不是越多越好：写放大、优化器成本估算受影响。
- 覆盖索引不是"查所有列"，而是"查询列都在索引里"。

## 9. 性能与风险

索引失效是慢查询常见根因；用 `EXPLAIN ANALYZE`（MySQL 8.0.18+）看实际行数与耗时。高频更新列建索引要评估写代价；区分度低的列（如 status）不适合单独建索引。NULL 值在索引中的处理需注意（`IS NULL` 可用索引）。

## 10. 面试问题

1. 为什么用 B+Tree 而不是 B 树/哈希？答：范围查询、磁盘 IO 次数、稳定高度。
2. 聚簇索引与二级索引的区别？答：叶子存整行 vs 存主键。
3. 什么是回表和覆盖索引？答：二级索引查主键再回聚簇；查询列都在索引则免回表。
4. 最左前缀原则？答：联合索引从第一列连续匹配。
5. 索引失效场景？答：函数、隐式转换、前导模糊、OR、不满足最左前缀。

## 11. 验收标准

示例通过；独立练习能判定联合索引可用性与 5 种失效；能读 `EXPLAIN` 关键列。

## 12. 参考资料

- [MySQL 8.0 索引优化](https://dev.mysql.com/doc/refman/8.0/en/optimization-indexes.html)
- [MySQL 8.0 EXPLAIN](https://dev.mysql.com/doc/refman/8.0/en/explain-output.html)