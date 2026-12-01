ALTER TABLE approval_application ADD COLUMN ended_at DATETIME(6) NULL;
ALTER TABLE approval_task
    ADD COLUMN activated_at DATETIME(6) NULL,
    ADD COLUMN completed_at DATETIME(6) NULL,
    ADD COLUMN comment VARCHAR(1000) CHARACTER SET utf8mb4 NULL,
    ADD COLUMN pending_application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (CASE WHEN status='PENDING' THEN application_id ELSE NULL END) STORED,
    ADD UNIQUE KEY uk_one_pending_task(pending_application_id),
    ADD CHECK (version>=0),
    ADD INDEX idx_task_pending_page(approver_id,status,activated_at DESC,id DESC),
    ADD INDEX idx_task_completed_page(approver_id,status,completed_at DESC,id DESC);
UPDATE approval_task SET activated_at=created_at WHERE status='PENDING';

ALTER TABLE approval_history
    ADD COLUMN task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN actor_name VARCHAR(100) CHARACTER SET utf8mb4 NULL,
    ADD COLUMN comment VARCHAR(1000) CHARACTER SET utf8mb4 NULL,
    ADD COLUMN after_status VARCHAR(16) NULL,
    ADD COLUMN application_version BIGINT NULL,
    ADD FOREIGN KEY (task_id) REFERENCES approval_task(id),
    ADD INDEX idx_history_application(application_id,id);
UPDATE approval_history h JOIN user_account u ON u.id=h.actor_id SET h.actor_name=u.display_name;

-- 同一人可兼任多个节点，去重键须包含任务／操作维度。
ALTER TABLE user_notification
    ADD COLUMN event_key VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    DROP INDEX uk_notification_event,
    ADD UNIQUE KEY uk_notification_event_key(recipient_id,application_id,event_type,event_key),
    ADD INDEX idx_notification_page(recipient_id,created_at DESC,id DESC),
    ADD INDEX idx_notification_unread(recipient_id,read_at,created_at DESC,id DESC);
UPDATE user_notification n JOIN approval_task t
    ON t.application_id=n.application_id AND t.sequence_no=1
    SET n.event_key=t.id WHERE n.event_type='TASK_ASSIGNED';

ALTER TABLE business_outbox
    ADD COLUMN event_key VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    DROP INDEX uk_outbox_application_event,
    ADD UNIQUE KEY uk_outbox_event_key(application_id,event_type,event_key);

CREATE TABLE approval_operation (
    user_id BIGINT NOT NULL,
    operation VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARBINARY(128) NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    result_json LONGTEXT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(user_id,operation,idempotency_key),
    FOREIGN KEY (user_id) REFERENCES user_account(id),
    CHECK (operation IN ('APPROVE','REJECT','WITHDRAW')),
    CHECK (result_json IS NULL OR JSON_VALID(result_json))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
