CREATE TABLE receipt_identity (
    kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY(kind,fingerprint)
) ENGINE=InnoDB;
CREATE TABLE receipt_fingerprint (
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_id BIGINT NOT NULL,
    kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY(application_id,kind,fingerprint),
    FOREIGN KEY(application_id) REFERENCES approval_application(id),
    FOREIGN KEY(owner_id) REFERENCES user_account(id),
    INDEX idx_receipt_match(kind,fingerprint,application_id)
) ENGINE=InnoDB;
CREATE TABLE receipt_warning (
    application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    matched_application_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(application_id,kind,matched_application_id),
    FOREIGN KEY(application_id) REFERENCES approval_application(id),
    FOREIGN KEY(matched_application_id) REFERENCES approval_application(id)
) ENGINE=InnoDB;

-- 回填旧报销的已提交材料索引；状态在查询时判断，不把已撤回/驳回当作在用报销。
INSERT INTO receipt_fingerprint(application_id,owner_id,kind,fingerprint)
SELECT DISTINCT a.id,a.owner_id,'CONTENT_SHA256',f.sha256
FROM approval_application a JOIN business_document d ON d.application_id=a.id
JOIN JSON_TABLE(d.body_json,'$.expenses[*]' COLUMNS(
    NESTED PATH '$.attachmentIds[*]' COLUMNS(attachment_id CHAR(36) PATH '$')
)) j
JOIN application_attachment f ON f.id=j.attachment_id AND f.application_id=a.id
WHERE a.application_type='REIMBURSEMENT' AND a.status<>'DRAFT';

INSERT INTO receipt_fingerprint(application_id,owner_id,kind,fingerprint)
SELECT DISTINCT a.id,a.owner_id,'NUMBER',SHA2(UPPER(REPLACE(REPLACE(TRIM(j.receipt_number),' ',''),'-','')),256)
FROM approval_application a JOIN business_document d ON d.application_id=a.id
JOIN JSON_TABLE(d.body_json,'$.expenses[*]' COLUMNS(
    receipt_number VARCHAR(100) PATH '$.receiptNumber' NULL ON EMPTY,
    without_receipt INT PATH '$.withoutReceipt' DEFAULT '0' ON EMPTY
)) j
WHERE a.application_type='REIMBURSEMENT' AND a.status<>'DRAFT' AND COALESCE(j.without_receipt,0)=0
AND REGEXP_LIKE(UPPER(REPLACE(REPLACE(TRIM(j.receipt_number),' ',''),'-','')),'^[A-Z0-9]{4,64}$','c');

INSERT INTO receipt_identity SELECT DISTINCT kind,fingerprint FROM receipt_fingerprint;
