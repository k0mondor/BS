ALTER TABLE business_outbox
    ADD COLUMN attempts INT NOT NULL DEFAULT 0,
    ADD COLUMN available_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    ADD COLUMN lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN lease_until DATETIME(6) NULL,
    ADD COLUMN delivered_at DATETIME(6) NULL,
    ADD COLUMN last_error VARCHAR(64) NULL,
    ADD CONSTRAINT chk_outbox_status CHECK (status IN ('PENDING','PROCESSING','DELIVERED','DEAD')),
    ADD CONSTRAINT chk_outbox_attempts CHECK (attempts >= 0),
    ADD CONSTRAINT chk_outbox_lease CHECK (
        (status='PROCESSING' AND lease_token IS NOT NULL AND lease_until IS NOT NULL)
        OR (status<>'PROCESSING' AND lease_token IS NULL AND lease_until IS NULL)),
    ADD INDEX idx_outbox_poll(status,available_at,id),
    ADD INDEX idx_outbox_age(status,created_at);

-- 人工重放必须留下操作原因，保留原事件 ID 以维持下游去重语义。
CREATE TABLE outbox_redrive_audit (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operator VARCHAR(100) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    previous_attempts INT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_redrive_event(event_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
