CREATE TABLE login_session (
 session_id CHAR(36) NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 auth_version BIGINT NOT NULL,
 refresh_token_hash CHAR(64) NOT NULL UNIQUE,
 expires_at TIMESTAMP(6) NOT NULL,
 revoked_at TIMESTAMP(6) NULL,
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY (user_id) REFERENCES user_account(id),
 INDEX idx_session_user(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
