package com.bs.approval.domain.travel;

import java.time.Instant;
import java.util.List;

/** 所有表决写入在申请锁及任务锁之后；节点任务保持唯一，成员表保存各人的决定。 */
public interface GroupStore {
    record Outcome(boolean completed, ApprovalStore.Action action) {}
    record Vote(String userId,String displayName,String status,String comment,Instant decidedAt) {}
    Outcome vote(ApprovalStore.Task task,long actor,ApprovalStore.Action action,String comment);
    List<Vote> votes(String taskId);
    void cancelPending(String applicationId);
}
