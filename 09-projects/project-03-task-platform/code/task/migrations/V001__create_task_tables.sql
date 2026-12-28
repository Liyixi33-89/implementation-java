-- V001 基线：从空库创建 task_spec 与 task_audit 两张表及全部索引。
-- 本文件是 Schema 初始化的唯一真源（与 MysqlTaskScheduler.SCHEMA_COLUMNS / SCHEMA_INDEXES 对齐）；
-- 全部语句必须幂等（IF NOT EXISTS），且不得包含 DROP / TRUNCATE / DELETE。

CREATE TABLE IF NOT EXISTS task_spec (
    task_id           VARCHAR(64)  NOT NULL PRIMARY KEY,
    handler           VARCHAR(64)  NOT NULL,
    max_retries       INT          NOT NULL,
    timeout_ms        BIGINT       NOT NULL,
    retry_backoff_ms  BIGINT       NOT NULL DEFAULT 0,
    -- 状态机：PENDING → RUNNING → SUCCEEDED / FAILED → DEAD；任意非终态可 CANCELLED
    status            VARCHAR(16)  NOT NULL,
    lease_token       BIGINT       NOT NULL DEFAULT 0,
    owner             VARCHAR(64)  NULL,
    lease_deadline_ms BIGINT       NOT NULL DEFAULT 0,
    attempts          INT          NOT NULL DEFAULT 0,
    next_run_at_ms    BIGINT       NOT NULL DEFAULT 0,
    last_error        VARCHAR(512) NULL,
    result            VARCHAR(512) NULL,
    -- 抢占/查询索引：按状态 + 可运行时间筛选（SKIP LOCKED 只锁命中的行，不阻塞其他 worker）
    KEY idx_task_claimable (status, next_run_at_ms),
    -- 过期租约扫描（RUNNING + lease_deadline_ms）走索引，避免 filesort 锁全表
    KEY idx_task_lease (status, lease_deadline_ms),
    KEY idx_task_owner (owner)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS task_audit (
    audit_id BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id  VARCHAR(64)  NOT NULL,
    message  VARCHAR(512) NOT NULL,
    at_ms    BIGINT       NOT NULL,
    KEY idx_task_audit_task (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;