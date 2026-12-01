ALTER TABLE approval_application ADD COLUMN submitted_at DATETIME(6) NULL;

CREATE TABLE travel_rule_version (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    threshold_cents BIGINT NOT NULL,
    finance_user_id BIGINT NULL,
    leader_user_id BIGINT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CHECK (threshold_cents >= 0),
    FOREIGN KEY (finance_user_id) REFERENCES user_account(id),
    FOREIGN KEY (leader_user_id) REFERENCES user_account(id)
) ENGINE=InnoDB;
INSERT INTO travel_rule_version(id,threshold_cents) VALUES (1,1000000);
CREATE TABLE current_travel_rule (
    id INT NOT NULL PRIMARY KEY,
    version_id BIGINT NOT NULL,
    CHECK (id=1),
    FOREIGN KEY (version_id) REFERENCES travel_rule_version(id)
) ENGINE=InnoDB;
INSERT INTO current_travel_rule VALUES (1,1);
CREATE TABLE travel_approver_substitute (
    rule_version BIGINT NOT NULL,
    original_user_id BIGINT NOT NULL,
    substitute_user_id BIGINT NOT NULL,
    PRIMARY KEY(rule_version,original_user_id),
    FOREIGN KEY (rule_version) REFERENCES travel_rule_version(id),
    FOREIGN KEY (original_user_id) REFERENCES user_account(id),
    FOREIGN KEY (substitute_user_id) REFERENCES user_account(id),
    CHECK (original_user_id<>substitute_user_id)
) ENGINE=InnoDB;

CREATE TABLE application_attachment (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    owner_id BIGINT NOT NULL,
    original_name VARCHAR(200) NOT NULL,
    content_type VARCHAR(64) NOT NULL,
    size_bytes BIGINT NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    deleted_at DATETIME(6) NULL,
    FOREIGN KEY (application_id) REFERENCES approval_application(id) ON DELETE SET NULL,
    FOREIGN KEY (owner_id) REFERENCES user_account(id),
    CHECK (size_bytes>0),
    INDEX idx_attachment_application(application_id,deleted_at),
    INDEX idx_attachment_cleanup(deleted_at,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE submission_snapshot (
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    rule_version BIGINT NOT NULL,
    business_json LONGTEXT NOT NULL,
    route_json LONGTEXT NOT NULL,
    snapshot_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    submitted_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY (application_id) REFERENCES approval_application(id),
    FOREIGN KEY (rule_version) REFERENCES travel_rule_version(id),
    CHECK (JSON_VALID(business_json)), CHECK (JSON_VALID(route_json))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE approval_task (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sequence_no INT NOT NULL,
    role_code VARCHAR(32) NOT NULL,
    approver_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_task_sequence(application_id,sequence_no),
    FOREIGN KEY (application_id) REFERENCES approval_application(id),
    FOREIGN KEY (approver_id) REFERENCES user_account(id),
    CHECK (status IN ('WAITING','PENDING','APPROVED','REJECTED','CANCELLED')),
    INDEX idx_task_assignee(approver_id,status,created_at,id)
) ENGINE=InnoDB;
CREATE TABLE approval_history (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    actor_id BIGINT NOT NULL,
    action VARCHAR(32) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY (application_id) REFERENCES approval_application(id),
    FOREIGN KEY (actor_id) REFERENCES user_account(id)
) ENGINE=InnoDB;
CREATE TABLE user_notification (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    recipient_id BIGINT NOT NULL,
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    read_at DATETIME(6) NULL,
    UNIQUE KEY uk_notification_event(recipient_id,application_id,event_type),
    FOREIGN KEY (recipient_id) REFERENCES user_account(id),
    FOREIGN KEY (application_id) REFERENCES approval_application(id)
) ENGINE=InnoDB;
CREATE TABLE business_outbox (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    payload_json JSON NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY (application_id) REFERENCES approval_application(id),
    UNIQUE KEY uk_outbox_application_event(application_id,event_type)
) ENGINE=InnoDB;
CREATE TABLE submission_idempotency (
    user_id BIGINT NOT NULL,
    idempotency_key VARBINARY(128) NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    result_version BIGINT NULL,
    first_task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    node_count INT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(user_id,idempotency_key),
    FOREIGN KEY (user_id) REFERENCES user_account(id)
) ENGINE=InnoDB;
