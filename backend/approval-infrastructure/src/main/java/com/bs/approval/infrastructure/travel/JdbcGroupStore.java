package com.bs.approval.infrastructure.travel;

import com.bs.approval.domain.travel.*;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcGroupStore implements GroupStore {
    private final JdbcTemplate jdbc;
    public JdbcGroupStore(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    @Override public Outcome vote(ApprovalStore.Task task,long actor,ApprovalStore.Action action,String comment) {
        if ("SINGLE".equals(task.mode())) return new Outcome(true,action);
        if (jdbc.update("""
                UPDATE approval_vote SET status=?,comment=?,decided_at=UTC_TIMESTAMP(6)
                WHERE task_id=? AND user_id=? AND status='PENDING'
                """,action==ApprovalStore.Action.APPROVE?"APPROVED":"REJECTED",comment,task.id(),actor)!=1) {
            throw ApprovalRules.conflict("已经表决或该表决已失效");
        }
        var statuses=jdbc.queryForList("SELECT status FROM approval_vote WHERE task_id=? ORDER BY user_id FOR UPDATE",String.class,task.id());
        boolean completed="ALL".equals(task.mode())
                ? action==ApprovalStore.Action.REJECT || statuses.stream().filter(status->!status.equals("CANCELLED")).allMatch("APPROVED"::equals)
                : action==ApprovalStore.Action.APPROVE || statuses.stream().noneMatch("PENDING"::equals);
        if (completed) jdbc.update("UPDATE approval_vote SET status='CANCELLED',decided_at=UTC_TIMESTAMP(6) WHERE task_id=? AND status='PENDING'",task.id());
        return new Outcome(completed,action);
    }
    @Override public List<Vote> votes(String taskId) {
        return jdbc.query("""
                SELECT v.user_id,u.display_name,v.status,v.comment,v.decided_at FROM approval_vote v
                JOIN user_account u ON u.id=v.user_id WHERE v.task_id=? ORDER BY v.user_id
                """,(rs,row)->new Vote(Long.toString(rs.getLong(1)),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getTimestamp(5)==null?null:rs.getTimestamp(5).toInstant()),taskId);
    }
    @Override public void cancelPending(String applicationId) {
        jdbc.update("""
                UPDATE approval_vote v JOIN approval_task t ON t.id=v.task_id
                SET v.status='CANCELLED',v.decided_at=UTC_TIMESTAMP(6)
                WHERE t.application_id=? AND v.status='PENDING'
                """,applicationId);
    }
}
