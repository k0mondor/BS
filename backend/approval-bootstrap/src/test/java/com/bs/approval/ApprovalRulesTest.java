package com.bs.approval;

import com.bs.approval.domain.travel.ApprovalRules;
import com.bs.approval.domain.travel.ApprovalStore;
import com.bs.approval.domain.travel.TravelFailure;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApprovalRulesTest {
    private final ApprovalStore.Application application = new ApprovalStore.Application("application", 1, "IN_REVIEW", 3);

    @Test
    void staleApplicationAndTaskVersionsCannotAdvanceWorkflow() {
        assertThrows(TravelFailure.class, () -> ApprovalRules.requireInReview(application, 2));
        var task = task("current", 1, 2, "PENDING", 1);
        assertThrows(TravelFailure.class, () -> ApprovalRules.requireCurrent(application, List.of(task), task.id(), 2, 0));
        assertEquals(task, ApprovalRules.requireCurrent(application, List.of(task), task.id(), 2, 1));
    }

    @Test
    void selfApprovalAndSkippingAnUnfinishedPredecessorAreRejected() {
        var self = task("self", 1, 1, "PENDING", 0);
        assertEquals(TravelFailure.Kind.FORBIDDEN, assertThrows(TravelFailure.class,
                () -> ApprovalRules.requireCurrent(application, List.of(self), self.id(), 1, 0)).kind());
        var first = task("first", 1, 2, "WAITING", 0);
        var second = task("second", 2, 3, "PENDING", 0);
        assertThrows(TravelFailure.class, () -> ApprovalRules.requireCurrent(application, List.of(first, second), second.id(), 3, 0));
    }

    private ApprovalStore.Task task(String id, int sequence, long approver, String status, long version) {
        return new ApprovalStore.Task(id, application.id(), sequence, "DEPARTMENT_MANAGER", approver, status, version);
    }
}
