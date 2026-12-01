ALTER TABLE approval_application DROP CHECK approval_application_chk_1;
ALTER TABLE approval_application ADD CONSTRAINT chk_application_type
    CHECK(application_type IN ('TRAVEL','PURCHASE','REIMBURSEMENT'));
CREATE TABLE business_document (
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    body_json LONGTEXT NOT NULL,
    linked_application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    CHECK(JSON_VALID(body_json)),
    FOREIGN KEY(application_id) REFERENCES approval_application(id) ON DELETE CASCADE,
    FOREIGN KEY(linked_application_id) REFERENCES approval_application(id),
    INDEX idx_document_source(linked_application_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE INDEX idx_application_owner_type_updated ON approval_application(owner_id,application_type,updated_at DESC,id DESC);
