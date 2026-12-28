# 任务调度表迁移目录

`task_schema.sql` 只描述**当前最新结构**（幂等建表 + 缺失列补齐），不是历史迁移链。
结构变更按版本追加迁移脚本，命名 `V<序号>__<说明>.sql`，由 `MysqlTaskScheduler.runMigrations()`
按文件名升序执行，并在 `task_schema_migration(version, applied_at_ms)` 中记录已应用版本（重复启动幂等）：

| 版本 | 说明 | 状态 |
| --- | --- | --- |
| V001 | `task_spec` 基线结构（等价于 `task_schema.sql`） | 已提供 |
| V002 | `task_audit` 表兜底（索引由 ensureSchema 的 ensureIndex 补齐） | 已提供 |

约束：

- 迁移脚本同样禁止 `DROP TABLE` / `TRUNCATE` / `DELETE` 等破坏性语句（数据清理归测试库专用脚本）；
- 迁移脚本必须幂等（`IF NOT EXISTS` / information_schema 判断），允许在已初始化库上重放；
- 新增可空列或带默认值列时，由 `MysqlTaskScheduler.ensureSchema()` 的 `ensureColumn` 兼容补齐；
- `ensureSchema()` 不止检查 `task_spec`，还会校验 `task_spec` / `task_audit` 两张表与必要列、索引；
- 结构变更需同步 `MysqlTaskScheduler.main()` 的离线 schema 自检关键字，避免门禁漏检。