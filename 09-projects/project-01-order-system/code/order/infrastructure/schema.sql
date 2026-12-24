-- 项目一订单系统 MySQL 8.0 物理模型（InnoDB，utf8mb4）
-- 与 OrderStorePort 语义一一对应；所有写操作在同一本地事务内提交。

DROP TABLE IF EXISTS consumed_event;
DROP TABLE IF EXISTS audit_log;
DROP TABLE IF EXISTS outbox_event;
DROP TABLE IF EXISTS stock_ledger;
DROP TABLE IF EXISTS reservation;
DROP TABLE IF EXISTS idempotency;
DROP TABLE IF EXISTS orders;
DROP TABLE IF EXISTS sku_stock;

CREATE TABLE sku_stock (
    sku              VARCHAR(64)  NOT NULL PRIMARY KEY,
    unit_price_cents INT          NOT NULL,
    total            INT          NOT NULL,
    available        INT          NOT NULL,
    locked           INT          NOT NULL,
    sold             INT          NOT NULL,
    CONSTRAINT ck_sku_conservation CHECK (available >= 0 AND locked >= 0 AND sold >= 0
                                          AND available + locked + sold = total)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE orders (
    order_no            VARCHAR(32)  NOT NULL PRIMARY KEY,
    user_id             VARCHAR(64)  NOT NULL,
    request_id          VARCHAR(64)  NOT NULL,
    sku                 VARCHAR(64)  NOT NULL,
    quantity            INT          NOT NULL,
    total_amount_cents  INT          NOT NULL,
    status              VARCHAR(16)  NOT NULL,
    version             INT          NOT NULL,
    created_at_ms       BIGINT       NOT NULL,
    UNIQUE KEY uk_order_user_request (user_id, request_id),
    KEY idx_order_sku (sku),
    CONSTRAINT fk_order_sku FOREIGN KEY (sku) REFERENCES sku_stock(sku)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE reservation (
    reservation_no VARCHAR(32) NOT NULL PRIMARY KEY,
    order_no       VARCHAR(32) NOT NULL,
    user_id        VARCHAR(64) NOT NULL,
    sku            VARCHAR(64) NOT NULL,
    quantity       INT         NOT NULL,
    status         VARCHAR(16) NOT NULL,
    version        INT         NOT NULL,
    UNIQUE KEY uk_reservation_order (order_no),
    KEY idx_reservation_sku_status (sku, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE idempotency (
    idempotency_key VARCHAR(130) NOT NULL PRIMARY KEY,
    user_id         VARCHAR(64)  NOT NULL,
    request_id      VARCHAR(64)  NOT NULL,
    fingerprint     CHAR(64)     NOT NULL,
    state           VARCHAR(20)  NOT NULL,
    order_no        VARCHAR(32)  NULL,
    claim_token     VARCHAR(64)  NOT NULL,
    lease_until_ms  BIGINT       NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE stock_ledger (
    ledger_id      VARCHAR(32) NOT NULL PRIMARY KEY,
    order_no       VARCHAR(32) NOT NULL,
    reservation_no VARCHAR(32) NOT NULL,
    sku            VARCHAR(64) NOT NULL,
    action         VARCHAR(16) NOT NULL,
    delta_available INT NOT NULL,
    delta_locked   INT NOT NULL,
    delta_sold     INT NOT NULL,
    UNIQUE KEY uk_ledger_order_action (order_no, action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE outbox_event (
    event_id          VARCHAR(32) NOT NULL PRIMARY KEY,
    order_no          VARCHAR(32) NOT NULL,
    event_type        VARCHAR(32) NOT NULL,
    aggregate_version INT         NOT NULL,
    payload           VARCHAR(512) NOT NULL,
    status            VARCHAR(16) NOT NULL,
    owner             VARCHAR(64) NULL,
    lease_until_ms    BIGINT      NOT NULL,
    retry_count       INT         NOT NULL,
    KEY idx_outbox_status (status, lease_until_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE audit_log (
    audit_id  VARCHAR(32)  NOT NULL PRIMARY KEY,
    user_id   VARCHAR(64)  NOT NULL,
    action    VARCHAR(32)  NOT NULL,
    target_id VARCHAR(32)  NOT NULL,
    detail    VARCHAR(512) NOT NULL,
    at_ms     BIGINT       NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE consumed_event (
    event_id   VARCHAR(32) NOT NULL PRIMARY KEY,
    order_no   VARCHAR(32) NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    consumed_at_ms BIGINT   NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 全局递增序列：并发连接下通过 LAST_INSERT_ID 原子取号（替代进程内 seq）
CREATE TABLE id_seq (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
