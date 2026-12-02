package com.bs.approval.domain.ocr;

import java.time.LocalDate;
import java.util.Optional;

/** 任务租约只保护识别执行；业务写入仍需申请版本和用户确认。 */
public interface OcrStore {
    record Recognition(String provider,String rawText,boolean truncated,String receiptNumber,LocalDate occurredOn,Long amountCents) {}
    record Job(String id,String applicationId,String attachmentId,long ownerId,String requestHash,String status,
               int attempts,String error,Recognition recognition,String confirmationKey,String confirmationHash,Long confirmedVersion) {}
    record Claim(String id,String attachmentId,String sha256,String contentType,String token,int attempt) {}
    record ConfirmedFields(long expectedVersion,String expenseId,String receiptNumber,LocalDate occurredOn,Long amountCents) {}
    Optional<Job> request(long owner,String key);
    Optional<Job> find(String id);
    Job lock(String id);
    Job create(String id,String app,String attachment,long owner,String key,String hash,String sha256,String contentType);
    int count(String app);
    void confirm(String id,String key,String hash,long version,ConfirmedFields fields);
    Optional<Claim> claim(int leaseSeconds,int maxAttempts);
    boolean complete(Claim claim,Recognition recognition);
    boolean fail(Claim claim,boolean terminal,String code,int retrySeconds);
}
