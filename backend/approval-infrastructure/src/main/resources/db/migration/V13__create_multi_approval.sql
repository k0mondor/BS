ALTER TABLE approval_task
    ADD COLUMN decision_mode VARCHAR(8) NOT NULL DEFAULT 'SINGLE',
    ADD COLUMN participant_ids JSON NULL,
    ADD CONSTRAINT chk_task_mode CHECK(decision_mode IN ('SINGLE','ALL','ANY'));

CREATE TABLE fixed_rule_group (
    rule_version BIGINT NOT NULL,
    role_code VARCHAR(32) NOT NULL,
    decision_mode VARCHAR(8) NOT NULL,
    participant_ids JSON NOT NULL,
    PRIMARY KEY(rule_version,role_code),
    FOREIGN KEY(rule_version) REFERENCES travel_rule_version(id),
    CHECK(decision_mode IN ('ALL','ANY')),
    CHECK(role_code IN ('DEPARTMENT_MANAGER','FINANCE_APPROVER','COMPANY_LEADER'))
) ENGINE=InnoDB;

CREATE TABLE approval_vote (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    comment VARCHAR(1000) NULL,
    decided_at DATETIME(6) NULL,
    PRIMARY KEY(task_id,user_id),
    FOREIGN KEY(task_id) REFERENCES approval_task(id),
    FOREIGN KEY(user_id) REFERENCES user_account(id),
    CHECK(status IN ('PENDING','APPROVED','REJECTED','CANCELLED')),
    INDEX idx_vote_user(user_id,status,task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE fixed_rule_audit (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    previous_version BIGINT NOT NULL,
    published_version BIGINT NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY(actor_id) REFERENCES user_account(id),
    FOREIGN KEY(previous_version) REFERENCES travel_rule_version(id),
    FOREIGN KEY(published_version) REFERENCES travel_rule_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
