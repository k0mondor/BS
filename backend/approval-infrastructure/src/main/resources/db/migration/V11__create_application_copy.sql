ALTER TABLE approval_application
    ADD COLUMN original_application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT fk_application_original FOREIGN KEY(original_application_id) REFERENCES approval_application(id),
    ADD CONSTRAINT chk_application_not_own_origin CHECK(original_application_id IS NULL OR original_application_id<>id),
    ADD INDEX idx_application_original(original_application_id);

-- 结果保留，即使新草稿以后被删除，同一 key 也不会再次创建一张申请。
CREATE TABLE application_copy_request (
    owner_id BIGINT NOT NULL,
    idempotency_key VARBINARY(128) NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    original_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    new_application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    application_type VARCHAR(16) NULL,
    application_number VARCHAR(40) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(owner_id,idempotency_key),
    FOREIGN KEY(owner_id) REFERENCES user_account(id),
    FOREIGN KEY(original_id) REFERENCES approval_application(id),
    INDEX idx_copy_original(original_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
