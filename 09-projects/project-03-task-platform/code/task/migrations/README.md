# 任务调度表迁移目录

本目录是 Schema 初始化的**唯一真源**：`MysqlTaskScheduler.ensureSchema()` 用 MySQL advisory lock
（`GET_LOCK`）串行化多实例初始化后，按文件名升序执行 `V<序号>__<说明>.sql`，并在
`task_schema_migration(version, applied_at_ms)` 记录已应用版本（重复启动幂等）。

`task_schema.sql` 已降级为**纯模型文档**（只含注释，不含建表语句），不再参与运行时初始化。

| 版本 | 说明 | 状态 |
| --- | --- | --- |
| V001 | `task_spec` + `task_audit` 基线结构（含全部索引） | 已提供 |
| V002 | 索引核对占位（无结构变更） | 已提供 |

两种库的统一路径：

- **新数据库（空库）**：从 V001 起逐版本向上升级。
- **已有数据库**：先查 `task_schema_migration` 已应用版本，按序补跑未应用的版本。

约束：

- 迁移脚本必须幂等（`IF NOT EXISTS` / information_schema 判断），允许在已初始化库上重放；
- 迁移脚本禁止 `DROP TABLE` / `TRUNCATE` / `DELETE` 等破坏性语句（数据清理归测试库专用脚本）；
- 结构真源集中在 `MysqlTaskScheduler.SCHEMA_COLUMNS` / `SCHEMA_INDEXES`（类型、NULL、默认值、索引列顺序）；
- 启动时 `verifySchema()` 完整校验表、列类型/NULL/默认值、索引名与列顺序，任何偏离直接失败，
  不会「带病启动」；结构被误删时可显式调用 `repairSchemaIfMissing()` 补建缺失项；
- 结构变更需同步迁移脚本、`SCHEMA_COLUMNS`/`SCHEMA_INDEXES` 与 `main()` 的离线自检关键字。