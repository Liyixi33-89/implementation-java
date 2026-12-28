-- 补充审计表与索引占位迁移：
-- task_audit 与 idx_task_claimable / idx_task_lease / idx_task_owner / idx_task_audit_task
-- 由 task_schema.sql 与 ensureSchema() 的 ensureIndex 补齐；本脚本只做幂等建表兜底，避免重复建索引报错。

CREATE TABLE IF NOT EXISTS task_audit (
    audit_id BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id  VARCHAR(64)  NOT NULL,
    message  VARCHAR(512) NOT NULL,
    at_ms    BIGINT       NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;