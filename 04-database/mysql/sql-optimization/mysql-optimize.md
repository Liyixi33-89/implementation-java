---
title: 慢 SQL 与深分页
id: mysql-optimize
category: database
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["mysql-index"]
tags: ["MySQL", "SlowSQL", "Pagination"]
estimated_hours: 4
---

# 慢 SQL 与深分页

## 1. 学习目标

说清深分页为什么慢与三种改写（游标、延迟关联、限制页码范围）；会读 `EXPLAIN` 的 `type/Extra` 判断索引使用情况；能用 `EXPLAIN ANALYZE` 对比优化前后；知道慢查询日志与连接池耗尽的排查路径。

## 2. 前置知识

`mysql-index`：[B+Tree 与执行计划](../index/mysql-index.md)。

## 3. 核心概念

- **深分页**：`LIMIT 100000, 20` 的简化模型是「扫描并丢弃前 10 万行」——**这是成本模型，不是精确值**：实际扫描成本取决于索引（是否覆盖索引、是否能按 `ORDER BY` 顺序读）、WHERE 过滤条件、执行计划（是否 filesort/临时表）。确认手段要分清（DB-005）：
  - **`EXPLAIN ANALYZE`**（8.0.18+）展示的是执行迭代器的**实际行数（rows）、循环次数（loops）与耗时（actual time）**，不是传统意义上独立的 `rows examined` 指标；
  - **慢查询日志 / Performance Schema**（如 `events_statements_history` 的 `ROWS_EXAMINED`、`performance_schema` 相关表）才提供扫描行数类统计。
- **游标分页**：`WHERE id > lastId ORDER BY id LIMIT n`，利用索引直接定位（只能顺序翻页）。
- **延迟关联**：`SELECT * FROM t JOIN (SELECT id FROM t WHERE ... LIMIT offset, n) x USING(id)`——内层走覆盖索引只扫 id，外层按主键回表只取 n 行。
- **`EXPLAIN` 的 `type`**：`const`（唯一）、`ref`、`range`、`index`、`ALL`（全表）。
- **`Extra`**：`Using index`（覆盖索引）、`Using where`（回表后过滤）、`Using filesort`。
- **`EXPLAIN ANALYZE`**：MySQL 8.0.18+ 真实执行并给实际行数与耗时。

## 4. 底层原理

InnoDB 按索引顺序读取；`OFFSET` 之前的所有行必须被扫描并丢弃，成本随 offset 增长（通常是线性，但受索引/过滤条件/是否回表影响，不是精确的 `offset + n`——`EXPLAIN ANALYZE` 的 `actual rows` 才是实测值）。延迟关联把"大范围扫描"限制在窄索引（id）上，外层只对最终 n 行回表。`type=ALL` 表示全表扫描（无可用索引或优化器放弃索引）；`Using index` 表示查询列都在索引中、无需回表。

## 5. 执行流程

慢查询日志 → 找 top 慢 SQL → `EXPLAIN` 看 `type/key/rows/Extra` → 判断索引失效或回表 → 改写（加索引/改写 SQL）→ `EXPLAIN ANALYZE` 对比实际耗时 → 回归验证。

## 6. 代码示例

[MysqlOptimizeDemo.java](../examples/MysqlOptimizeDemo.java)：10 万行表模拟——深分页扫描 offset+limit 行、游标分页只扫返回行、延迟关联内层扫索引+外层回表仅 n 行、EXPLAIN type 等级、超总数返回空。

```powershell
java 04-database/mysql/examples/MysqlOptimizeDemo.java
```

期望 `PASS MysqlOptimizeDemo`。示例为成本模型模拟，未连接真实 MySQL。

## 7. 实战练习

1. 10 万行，`offset=99000, limit=10` 扫描 99010 行；断言游标分页只扫 10 行；
2. 延迟关联断言回表行数只有 10 行，远少于深分页；
3. 构造 `type=const/ref/range/ALL` 四种场景并排序；
4. 说明 `Using index` 与 `Using where` 的差别；
5. 写出把深分页 SQL 改成游标分页的两种方式及各自限制（不能跳页）。

## 8. 常见问题

- 深分页不优化，接口随页码变慢。
- 游标分页不能跳页，需要业务接受"下一页"模式。
- `ORDER BY` 与索引顺序不一致产生 `Using filesort`。
- 索引列上做函数/隐式转换导致 `type=ALL`（见 `mysql-index`）。
- 只优化 SQL 不看连接池：连接池耗尽可能是慢 SQL + 长事务共同导致。

## 9. 性能与风险

`EXPLAIN ANALYZE` 会真实执行，避免在高峰跑大查询。慢日志阈值要设合理（如 200ms）。覆盖索引可避免回表但要考虑索引列数。`COUNT(*)` 在大表上有成本，可用近似或缓存。

## 10. 面试问题

1. 深分页为什么慢？怎么优化？答：扫描丢弃前 N 行；游标 / 延迟关联。
2. `Using index` 与 `Using where` 的区别？答：覆盖索引 vs 回表过滤。
3. `EXPLAIN` 的 `type` 有哪些？答：system/const/eq_ref/ref/range/index/ALL。
4. 游标分页的缺点？答：不能跳页。
5. 如何发现慢 SQL？答：慢查询日志 + `mysqldumpslow` / `pt-query-digest`。

## 11. 验收标准

示例通过；独立练习能对比三种分页的扫描成本；能读 `EXPLAIN` 关键列并给出改写方案。

## 12. 参考资料

- [MySQL 8.0 优化 SELECT 语句](https://dev.mysql.com/doc/refman/8.0/en/select-optimization.html)
- [MySQL 8.0 EXPLAIN ANALYZE](https://dev.mysql.com/doc/refman/8.0/en/explain.html)