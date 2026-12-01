package com.bs.approval.domain.travel;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface DelegationStore {
    record Result(String operationId,String applicationId,String taskId,String fromUserId,String toUserId,
                  long applicationVersion,long taskVersion) {}
    record Entry(String id,String fromUserId,String toUserId,String reason,long applicationVersion,long taskVersion,Instant createdAt) {}
    Optional<Result> claim(long actor,String key,String digest);
    void validateTarget(ApprovalStore.Task task,long target);
    void transfer(ApprovalStore.Task task,long actor,long target,String reason,Result result);
    void complete(long actor,String key,Result result);
    List<Entry> history(String taskId);
}
