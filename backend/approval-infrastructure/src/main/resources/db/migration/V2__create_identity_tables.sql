CREATE TABLE department (
    id BIGINT NOT NULL AUTO_INCREMENT,
    code VARCHAR(32) NOT NULL,
    name VARCHAR(100) NOT NULL,
    manager_user_id BIGINT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_department_code UNIQUE (code),
    CONSTRAINT uk_department_name UNIQUE (name),
    CONSTRAINT ck_department_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE user_account (
    id BIGINT NOT NULL AUTO_INCREMENT,
    username VARCHAR(64) NOT NULL,
    email_normalized VARCHAR(254) NOT NULL,
    display_name VARCHAR(100) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    requested_department_id BIGINT NULL,
    department_id BIGINT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING_DEPARTMENT',
    auth_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uk_user_username UNIQUE (username),
    CONSTRAINT uk_user_email UNIQUE (email_normalized),
    CONSTRAINT fk_user_requested_department FOREIGN KEY (requested_department_id) REFERENCES department(id),
    CONSTRAINT fk_user_department FOREIGN KEY (department_id) REFERENCES department(id),
    CONSTRAINT ck_user_status CHECK (status IN ('PENDING_DEPARTMENT', 'ACTIVE', 'DISABLED')),
    CONSTRAINT ck_user_active_department CHECK (status <> 'ACTIVE' OR department_id IS NOT NULL),
    CONSTRAINT ck_user_auth_version CHECK (auth_version >= 0),
    CONSTRAINT ck_user_password_hash CHECK (password_hash LIKE '{bcrypt}$2%'),
    CONSTRAINT ck_user_username CHECK (CHAR_LENGTH(TRIM(username)) > 0 AND username = TRIM(username)),
    CONSTRAINT ck_user_email CHECK (CHAR_LENGTH(TRIM(email_normalized)) > 0 AND email_normalized = TRIM(email_normalized))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE department
    ADD CONSTRAINT fk_department_manager FOREIGN KEY (manager_user_id) REFERENCES user_account(id);

CREATE TABLE `role` (
    id BIGINT NOT NULL AUTO_INCREMENT,
    role_code VARCHAR(32) NOT NULL,
    name VARCHAR(100) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    PRIMARY KEY (id),
    CONSTRAINT uk_role_code UNIQUE (role_code),
    CONSTRAINT ck_role_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE user_role (
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, role_id),
    CONSTRAINT fk_user_role_user FOREIGN KEY (user_id) REFERENCES user_account(id),
    CONSTRAINT fk_user_role_role FOREIGN KEY (role_id) REFERENCES `role`(id),
    INDEX idx_user_role_role (role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
