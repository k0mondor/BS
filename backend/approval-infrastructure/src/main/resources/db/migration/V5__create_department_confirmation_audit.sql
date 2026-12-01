CREATE TABLE department_confirmation_audit (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    requested_department_id BIGINT NULL,
    confirmed_department_id BIGINT NOT NULL,
    before_status VARCHAR(32) NOT NULL,
    after_status VARCHAR(32) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    FOREIGN KEY (actor_id) REFERENCES user_account(id),
    FOREIGN KEY (user_id) REFERENCES user_account(id),
    FOREIGN KEY (requested_department_id) REFERENCES department(id),
    FOREIGN KEY (confirmed_department_id) REFERENCES department(id),
    INDEX idx_confirmation_user(user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
