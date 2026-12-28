-- 项目二秒杀预扣 MySQL 8.0 物理模型（InnoDB，utf8mb4）
-- 对应 docs/03 §3.5 表结构与唯一键；与 SeckillStorePort 语义一一对应。

DROP TABLE IF EXISTS sk_audit;
DROP TABLE IF EXISTS sk_seq;
DROP TABLE IF EXISTS sk_reconcile;
DROP TABLE IF EXISTS sk_audit;
DROP TABLE IF EXISTS sk_outbox;
DROP TABLE IF EXISTS sk_flow;
DROP TABLE IF EXISTS sk_orders;
DROP TABLE IF EXISTS sk_reservation;
DROP TABLE IF EXISTS sk_activity;

CREATE TABLE sk_activity (
    activity_id BIGINT   NOT NULL PRIMARY KEY,
    total       INT      NOT NULL,
    available   INT      NOT NULL,
    locked      INT      NOT NULL,
    sold        INT      NOT NULL,
    epoch       BIGINT   NOT NULL,
    frozen      TINYINT(1) NOT NULL DEFAULT 0,
    rebuilding  TINYINT(1) NOT NULL DEFAULT 0,
    active      TINYINT(1) NOT NULL DEFAULT 1,
    CONSTRAINT ck_sk_conservation CHECK (available >= 0 AND locked >= 0 AND sold >= 0
                                        AND available + locked + sold = total)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sk_reservation (
    reservation_no VARCHAR(64)  NOT NULL PRIMARY KEY,
    activity_id    BIGINT       NOT NULL,
    user_id        VARCHAR(64)  NOT NULL,
    quantity       INT          NOT NULL,
    request_hash   CHAR(64)     NOT NULL,
    status         VARCHAR(16)  NOT NULL,
    epoch          BIGINT       NOT NULL,
    order_no       VARCHAR(64)  NULL,
    receipt        VARCHAR(128) NULL,
    expire_at_ms   BIGINT       NOT NULL,
    UNIQUE KEY uk_sk_resv_user (activity_id, user_id),
    KEY idx_sk_resv_activity_status (activity_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sk_orders (
    order_no       VARCHAR(64)  NOT NULL PRIMARY KEY,
    reservation_no VARCHAR(64)  NOT NULL,
    activity_id    BIGINT       NOT NULL,
    user_id        VARCHAR(64)  NOT NULL,
    quantity       INT          NOT NULL,
    expire_at_ms   BIGINT       NOT NULL,
    status         VARCHAR(16)  NOT NULL,
    version        INT          NOT NULL,
    -- 跨系统 Redis 归还状态（NONE / DB_RELEASE_COMMITTED / REDIS_RELEASE_PENDING / REDIS_RELEASED）
    release_state  VARCHAR(24)  NOT NULL DEFAULT 'NONE',
    UNIQUE KEY uk_sk_order_resv (reservation_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sk_flow (
    flow_id        BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    flow_type      VARCHAR(16)  NOT NULL,
    biz_no         VARCHAR(64)  NOT NULL,
    activity_id    BIGINT       NOT NULL,
    quantity       INT          NOT NULL,
    delta_available INT         NOT NULL,
    delta_locked   INT          NOT NULL,
    delta_sold     INT          NOT NULL,
    at_ms          BIGINT       NOT NULL,
    UNIQUE KEY uk_sk_flow_type_biz (flow_type, biz_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sk_outbox (
    event_id          VARCHAR(96) NOT NULL PRIMARY KEY,
    aggregate_id      VARCHAR(64) NOT NULL,
    event_type        VARCHAR(32) NOT NULL,
    aggregate_version INT         NOT NULL,
    status            VARCHAR(16) NOT NULL,
    owner             VARCHAR(64) NULL,
    lease_until_ms    BIGINT      NOT NULL,
    retry_count       INT         NOT NULL,
    KEY idx_sk_outbox_status (status, lease_until_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sk_reconcile (
    diff_type         VARCHAR(32)  NOT NULL,
    biz_key           VARCHAR(96)  NOT NULL,
    rounds            INT          NOT NULL,
    status            INT          NOT NULL,
    expect_value      VARCHAR(128) NOT NULL,
    actual_value      VARCHAR(128) NOT NULL,
    watermark         BIGINT       NOT NULL,
    first_seen_at_ms  BIGINT       NOT NULL,
    PRIMARY KEY (diff_type, biz_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sk_audit (
    audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    message  VARCHAR(512) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 全局递增序列：并发连接/多进程下通过 LAST_INSERT_ID 原子取号（替代进程内 seq）
CREATE TABLE sk_seq (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
