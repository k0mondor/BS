CREATE TABLE task_delegation (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    from_user_id BIGINT NOT NULL,
    to_user_id BIGINT NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    application_version BIGINT NOT NULL,
    task_version BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY(task_id) REFERENCES approval_task(id),
    FOREIGN KEY(from_user_id) REFERENCES user_account(id),
    FOREIGN KEY(to_user_id) REFERENCES user_account(id),
    CHECK(from_user_id<>to_user_id),
    INDEX idx_delegation_task(task_id,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE task_delegation_request (
    user_id BIGINT NOT NULL,
    idempotency_key VARBINARY(128) NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    result_json LONGTEXT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(user_id,idempotency_key),
    FOREIGN KEY(user_id) REFERENCES user_account(id),
    CHECK(result_json IS NULL OR JSON_VALID(result_json))
) ENGINE=InnoDB;
CREATE TABLE task_reminder (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recipient_id BIGINT NOT NULL,
    round_no INT NOT NULL,
    task_version BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(task_id,recipient_id,round_no),
    FOREIGN KEY(task_id) REFERENCES approval_task(id),
    FOREIGN KEY(recipient_id) REFERENCES user_account(id),
    CHECK(round_no BETWEEN 1 AND 3)
) ENGINE=InnoDB;
CREATE INDEX idx_task_overdue ON approval_task(status,activated_at,id);
