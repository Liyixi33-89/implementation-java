# 数据库与缓存 / mysql/examples

[返回模块](../../README.md)

| 示例 | 主题 | 覆盖点 |
| --- | --- | --- |
| [SqlDemo](SqlDemo.java) | db-sql | 主键/唯一/外键约束、JOIN、聚合、稳定分页 |
| [JdbcDemo](JdbcDemo.java) | db-jdbc | 参数化防注入、提交、回滚、autoCommit 语义、关闭 |
| [IndexDemo](IndexDemo.java) | mysql-index | 有序索引、等值/范围查找、最左前缀、覆盖索引、失效清单 |
| [MvccDemo](MvccDemo.java) | mysql-mvcc | 版本链、ReadView 可见性、RR/RC 差异、回滚 |
| [MysqlLockDemo](MysqlLockDemo.java) | mysql-lock | S/X 行锁、间隙锁、死锁环、条件更新、先查后改竞态 |
| [MysqlOptimizeDemo](MysqlOptimizeDemo.java) | mysql-optimize | 深分页 vs 游标 vs 延迟关联、EXPLAIN type 等级 |
| [ReplicationDemo](ReplicationDemo.java) | mysql-replication | relay 与 applied 分离、读己之写位点栅栏、重放与冲突 |
| [ShardingDemo](ShardingDemo.java) | mysql-sharding | 取模分片路由、广播查询、跨分片 Top-K 归并、在线改表双写切流 |

示例用内存结构模拟关系、索引、MVCC 与锁语义，**未连接真实 MySQL**。[eng-it](../../../08-engineering/integration-testing/eng-it.md)说明集成测试设计，其登记示例也只模拟测试生命周期。