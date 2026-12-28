-- 项目三任务调度平台 MySQL 8.0 物理模型（InnoDB，utf8mb4）
-- 对应 TaskSpec / Task 状态：PENDING / RUNNING / SUCCEEDED / FAILED / DEAD / CANCELLED
-- 租约/fencing：lease_token 每次抢占递增；旧 token 提交必须被拒（条件更新 WHERE lease_token=? AND status='RUNNING'）
--
-- ⚠️ 本文件不是运行时初始化入口：Schema 初始化的唯一真源是 migrations/V*.sql
--    （MysqlTaskScheduler.ensureSchema() 用 GET_LOCK 串行化后按版本迁移并做结构校验）。
--    本文件仅保留为模型文档，便于离线阅读；结构变更请同时改 migrations 与
--    MysqlTaskScheduler.SCHEMA_COLUMNS / SCHEMA_INDEXES。
-- 说明：本文件不得包含 DROP TABLE / TRUNCATE / DELETE 等破坏性语句。
-- 测试数据清理见 task_test_cleanup.sql（仅允许在独立测试库显式执行）。

-- task_spec：任务配置与状态机
--   task_id VARCHAR(64) PK, handler VARCHAR(64), max_retries INT, timeout_ms BIGINT,
--   retry_backoff_ms BIGINT DEFAULT 0, status VARCHAR(16), lease_token BIGINT DEFAULT 0,
--   owner VARCHAR(64) NULL, lease_deadline_ms BIGINT DEFAULT 0, attempts INT DEFAULT 0,
--   next_run_at_ms BIGINT DEFAULT 0, last_error VARCHAR(512) NULL, result VARCHAR(512) NULL
--   KEY idx_task_claimable (status, next_run_at_ms)
--   KEY idx_task_lease (status, lease_deadline_ms)
--   KEY idx_task_owner (owner)

-- task_audit：审计流水
--   audit_id BIGINT PK AUTO_INCREMENT, task_id VARCHAR(64), message VARCHAR(512), at_ms BIGINT
--   KEY idx_task_audit_task (task_id)

-- task_schema_migration：已应用迁移版本
--   version VARCHAR(128) PK, applied_at_ms BIGINT