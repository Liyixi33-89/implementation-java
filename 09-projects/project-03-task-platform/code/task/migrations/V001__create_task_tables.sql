-- 基线迁移（等价于 task_schema.sql 的当前结构）：
-- 记录在 task_schema_migration 表中，保证后续迁移可从任意已初始化库平滑续跑。
-- 说明：本文件全部语句必须幂等（IF NOT EXISTS），且不得包含 DROP / TRUNCATE / DELETE。

CREATE TABLE IF NOT EXISTS task_spec (
    task_id           VARCHAR(64)  NOT NULL PRIMARY KEY,
    handler           VARCHAR(64)  NOT NULL,
    max_retries       INT          NOT NULL,
    timeout_ms        BIGINT       NOT NULL,
    retry_backoff_ms  BIGINT       NOT NULL DEFAULT 0,
    status            VARCHAR(16)  NOT NULL,
    lease_token       BIGINT       NOT NULL DEFAULT 0,
    owner             VARCHAR(64)  NULL,
    lease_deadline_ms BIGINT       NOT NULL DEFAULT 0,
    attempts          INT          NOT NULL DEFAULT 0,
    next_run_at_ms    BIGINT       NOT NULL DEFAULT 0,
    last_error        VARCHAR(512) NULL,
    result            VARCHAR(512) NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;