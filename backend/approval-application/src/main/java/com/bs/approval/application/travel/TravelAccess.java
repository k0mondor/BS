package com.bs.approval.application.travel;

import com.bs.approval.domain.identity.AccountStatus;
import com.bs.approval.domain.identity.AuthFailure;
import com.bs.approval.domain.identity.SessionStore;
import com.bs.approval.domain.identity.UserAccount;
import com.bs.approval.domain.travel.TravelFailure;
import com.bs.approval.domain.travel.TravelStore;
import com.bs.approval.domain.travel.WorkflowStore;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 在调用方事务中使用；所有写入从会话与授权状态开始加锁。 */
@Component
@Profile("mysql")
public class TravelAccess {
    private final SessionStore sessions;
    private final TravelStore travel;
    private final WorkflowStore workflow;

    public TravelAccess(SessionStore sessions, TravelStore travel, WorkflowStore workflow) {
        this.sessions = sessions;
        this.travel = travel;
        this.workflow = workflow;
    }

    public UserAccount reader(String sessionId, String username) {
        return sessions.current(sessionId, username, false).orElseThrow(AuthFailure::new);
    }

    public UserAccount writer(String sessionId, String username) {
        var actor = sessionWriter(sessionId, username);
        if (actor.status() != AccountStatus.ACTIVE || actor.departmentId() == null
                || !actor.roleCodes().contains("EMPLOYEE") || !travel.activeDepartment(actor.departmentId())) {
            throw new TravelFailure(TravelFailure.Kind.FORBIDDEN, "需要在用员工账号及已确认的有效部门");
        }
        return actor;
    }

    public UserAccount sessionWriter(String sessionId, String username) {
        return sessions.current(sessionId, username, true).orElseThrow(AuthFailure::new);
    }

    public TravelStore.Detail readable(String applicationId, long userId) {
        return workflow.accessible(applicationId, userId).orElseThrow(() ->
                new TravelFailure(TravelFailure.Kind.NOT_FOUND, "申请不存在"));
    }

    public static void requireEditable(TravelStore.Detail draft, long version) {
        if (version < 0 || version == Long.MAX_VALUE) {
            throw new TravelFailure(TravelFailure.Kind.INVALID, "版本号无效");
        }
        if (!"DRAFT".equals(draft.status()) || draft.version() != version) {
            throw new TravelFailure(TravelFailure.Kind.CONFLICT, "草稿版本或状态已变化，请重新获取");
        }
    }
}
