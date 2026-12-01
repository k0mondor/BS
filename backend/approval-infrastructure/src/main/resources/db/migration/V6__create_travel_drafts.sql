CREATE TABLE approval_application (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    application_number VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    application_type VARCHAR(16) NOT NULL,
    owner_id BIGINT NOT NULL,
    department_id BIGINT NOT NULL,
    title VARCHAR(200) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    budget_cents BIGINT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_application_number(application_number),
    FOREIGN KEY (owner_id) REFERENCES user_account(id),
    FOREIGN KEY (department_id) REFERENCES department(id),
    CHECK (application_type IN ('TRAVEL')),
    CHECK (status IN ('DRAFT','IN_REVIEW','APPROVED','REJECTED','WITHDRAWN')),
    CHECK (budget_cents IS NULL OR budget_cents BETWEEN 0 AND 100000000000000),
    CHECK (version >= 0),
    INDEX idx_application_owner_updated(owner_id, updated_at DESC, id DESC),
    INDEX idx_application_owner_status_updated(owner_id, status, updated_at DESC, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE travel_detail (
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    departure VARCHAR(200) NULL,
    destination VARCHAR(200) NULL,
    start_at DATETIME NULL,
    end_at DATETIME NULL,
    purpose VARCHAR(2000) NULL,
    companions VARCHAR(1000) NULL,
    transport VARCHAR(100) NULL,
    notes VARCHAR(2000) NULL,
    FOREIGN KEY (application_id) REFERENCES approval_application(id) ON DELETE CASCADE,
    CHECK (start_at IS NULL OR end_at IS NULL OR end_at >= start_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
