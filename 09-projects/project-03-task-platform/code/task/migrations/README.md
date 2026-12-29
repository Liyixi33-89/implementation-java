# 任务调度表迁移目录

本目录是 Schema 初始化的**唯一真源**：`MysqlTaskScheduler.ensureSchema()` 用 MySQL advisory lock
（`GET_LOCK`，锁名 = `task_schema_` + 数据库名 SHA-256 前 16 字节摘要，固定 44 字符 < 64 上限）串行化
多实例初始化后，按文件名升序执行 `V<序号>__<说明>.sql`，并在 `task_schema_migration(version, applied_at_ms)`
记录已应用版本（重复启动幂等）。

`task_schema.sql` 已降级为**纯模型文档**（只含注释，不含建表语句），不再参与运行时初始化。

| 版本 | 说明 | 状态 |
| --- | --- | --- |
| V001 | `task_spec` + `task_audit` 基线结构（含全部索引） | 已提供 |
| V002 | 索引核对占位（无结构变更） | 已提供 |

三种库状态的处理路径（`ensureSchema()`）：

| 数据库状态 | 处理方式 |
| --- | --- |
| 两张业务表都不存在且迁移历史为空 | 空库：从 V001 起逐版本执行迁移 |
| 两张业务表都不存在但迁移历史有记录 | 拒绝启动：提示业务表与迁移历史不一致，疑似误删表或连错库 |
| 两张表已存在、无迁移记录 | 识别的旧库：校验核心列 → 补缺失列/索引 → 完整校验 → 通过后才写入 `LEGACY_BASELINE` 基线记录 |
| 已有迁移记录（含 `LEGACY_BASELINE`） | 按记录补跑未应用版本；旧库基线视为已覆盖当前全部版本 |
| 只存在部分业务表 / 旧库缺核心列 | 拒绝启动并提示人工确认，不盲目打补丁 |

旧库升级**不会**把未实际执行的 V001/V002 标记为已应用；只写一条 `LEGACY_BASELINE` 记录，明确语义是「旧结构已受控升级到当前版本」。

约束：

- 迁移脚本必须幂等（`IF NOT EXISTS` / information_schema 判断），允许在已初始化库上重放；
- 迁移脚本禁止 `DROP TABLE` / `TRUNCATE` / `DELETE` 等破坏性语句（数据清理归测试库专用脚本）；
- 结构真源集中在 `MysqlTaskScheduler.SCHEMA_COLUMNS` / `SCHEMA_INDEXES`
  （列类型、NULL、默认值、AUTO_INCREMENT、索引名/列顺序/唯一性）；
- 启动时 `verifySchema()` 完整校验上述项，任何偏离直接失败，不会「带病启动」；
  结构被误删时可显式调用 `repairSchemaIfMissing()`（与迁移共用同一把 Schema 锁）；
- 默认值校验基于 `information_schema.COLUMN_DEFAULT`：MySQL 对「无默认值」与可空列显式 `DEFAULT NULL`
  都返回 NULL，两者按同一状态比较，不区分（需要区分时须解析 `SHOW CREATE TABLE`）；
- 锁释放检查 `RELEASE_LOCK` 返回值：业务失败时释放异常/返回值非 1 作为 suppressed 附加；
  业务成功但释放失败会记录 WARN 并把连接标记为不可复用；构造器初始化失败时会关闭已建连接；
- 旧库升级全程无 DELETE/DROP，保留原有任务与审计数据；迁移失败或校验失败都不写版本记录；
- 结构变更需同步迁移脚本、`SCHEMA_COLUMNS`/`SCHEMA_INDEXES` 与 `main()` 的离线自检关键字。