# 数据库与缓存 / mysql/examples

[返回模块](../../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [SqlDemo](SqlDemo.java) | db-sql | 主键/唯一/外键约束、JOIN、聚合、稳定分页 |
| [JdbcDemo](JdbcDemo.java) | db-jdbc | 参数化防注入、提交、回滚、autoCommit 语义、关闭 |
| [IndexDemo](IndexDemo.java) | mysql-index | 有序索引、等值/范围查找、最左前缀、覆盖索引、失效清单 |
| [MvccDemo](MvccDemo.java) | mysql-mvcc | 版本链、ReadView 可见性、RR/RC 差异、回滚 |

示例用内存结构模拟关系、索引与 MVCC 语义，**未连接真实 MySQL**；真实集成测试见 `eng-it`（planned）。