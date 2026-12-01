package com.bs.approval.domain.travel;

import java.util.List;

public interface ReminderStore {
    record Candidate(String taskId,String applicationId) {}
    List<Candidate> overdue(int delaySeconds,int intervalSeconds);
    int notifyDue(ApprovalStore.Task task,int delaySeconds,int intervalSeconds,long ownerId);
}
