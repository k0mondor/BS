package com.bs.approval.application.travel;

import com.bs.approval.domain.travel.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("mysql")
public class ReminderCommands {
    private final ApprovalStore approvals;
    private final ReminderStore reminders;
    public ReminderCommands(ApprovalStore approvals,ReminderStore reminders) { this.approvals=approvals; this.reminders=reminders; }
    @Transactional(timeout=10) public int send(ReminderStore.Candidate candidate,int delay,int interval) {
        var application=approvals.lockApplication(candidate.applicationId());
        if(!application.status().equals("IN_REVIEW")) return 0;
        var task=approvals.lockTasks(application.id()).stream().filter(t->t.id().equals(candidate.taskId())).findFirst().orElseThrow();
        return reminders.notifyDue(task,delay,interval,application.ownerId());
    }
}
