package com.bs.approval.infrastructure.travel;

import com.bs.approval.domain.travel.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcReminderStore implements ReminderStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public JdbcReminderStore(JdbcTemplate jdbc,ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    @Override public List<Candidate> overdue(int delay,int interval) {
        return jdbc.query("""
                SELECT t.id,t.application_id FROM approval_task t JOIN approval_application a ON a.id=t.application_id
                WHERE t.status='PENDING' AND a.status='IN_REVIEW' AND t.activated_at<=TIMESTAMPADD(SECOND,-?,UTC_TIMESTAMP(6))
                AND EXISTS (SELECT 1 FROM user_account u WHERE u.status='ACTIVE' AND
                ((t.decision_mode='SINGLE' AND u.id=t.approver_id) OR (t.decision_mode<>'SINGLE' AND EXISTS(SELECT 1 FROM approval_vote v WHERE v.task_id=t.id AND v.user_id=u.id AND v.status='PENDING')))
                AND EXISTS(SELECT 1 FROM user_role ur JOIN `role` r ON r.id=ur.role_id WHERE ur.user_id=u.id AND r.role_code=t.role_code AND r.status='ACTIVE')
                AND EXISTS(SELECT 1 FROM user_role ur JOIN `role` r ON r.id=ur.role_id WHERE ur.user_id=u.id AND r.role_code='EMPLOYEE' AND r.status='ACTIVE')
                AND NOT EXISTS(SELECT 1 FROM task_reminder r WHERE r.task_id=t.id AND r.recipient_id=u.id
                AND r.round_no=LEAST(3,1+FLOOR((TIMESTAMPDIFF(SECOND,t.activated_at,UTC_TIMESTAMP(6))-?)/?))))
                ORDER BY t.activated_at,t.id LIMIT 100
                """,(rs,row)->new Candidate(rs.getString(1),rs.getString(2)),delay,delay,interval);
    }
    @Override public int notifyDue(ApprovalStore.Task task,int delay,int interval,long owner) {
        if(!task.status().equals("PENDING")) return 0;
        var rounds=jdbc.queryForList("SELECT LEAST(3,1+FLOOR((TIMESTAMPDIFF(SECOND,activated_at,UTC_TIMESTAMP(6))-?)/?)) FROM approval_task WHERE id=? AND activated_at<=TIMESTAMPADD(SECOND,-?,UTC_TIMESTAMP(6))",
                Integer.class,delay,interval,task.id(),delay);
        if(rounds.isEmpty()) return 0;
        int round=rounds.getFirst();
        if(round<1) return 0;
        int sent=0;
        for(long recipient:new TreeSet<>(task.participants())) {
            if(recipient==owner) continue;
            if(!task.mode().equals("SINGLE") && jdbc.queryForObject("SELECT COUNT(*) FROM approval_vote WHERE task_id=? AND user_id=? AND status='PENDING'",Long.class,task.id(),recipient)==0) continue;
            var active=jdbc.queryForList("SELECT id FROM user_account WHERE id=? AND status='ACTIVE' FOR SHARE",Long.class,recipient);
            var roles=jdbc.queryForList("SELECT r.role_code FROM user_role ur JOIN `role` r ON r.id=ur.role_id WHERE ur.user_id=? AND r.status='ACTIVE' FOR SHARE",String.class,recipient);
            if(active.isEmpty() || !roles.contains("EMPLOYEE") || !roles.contains(task.roleCode())) continue;
            jdbc.update("INSERT INTO task_reminder(task_id,recipient_id,round_no,task_version) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE task_id=task_id",task.id(),recipient,round,task.version());
            // affected-row 行为依赖连接参数，不用它判断是否首次插入，改用事件唯一键做原子领取。
            String eventKey=task.id()+":"+round;
            String notification=UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO user_notification(id,recipient_id,application_id,event_type,event_key)
                    VALUES (?,?,?,'TASK_OVERDUE',?) ON DUPLICATE KEY UPDATE event_key=event_key
                    """,notification,recipient,task.applicationId(),eventKey);
            if(jdbc.queryForObject("SELECT COUNT(*) FROM user_notification WHERE id=?",Long.class,notification)==0) continue;
            String event=UUID.randomUUID().toString();
            try { jdbc.update("INSERT INTO business_outbox(id,application_id,event_type,event_key,payload_json) VALUES (?,?,'TASK_OVERDUE',?,?)",
                    event,task.applicationId(),task.id()+":"+recipient+":"+round,json.writeValueAsString(Map.of("schemaVersion",1,"taskId",task.id(),"taskVersion",task.version(),"round",round,"recipients",List.of(Long.toString(recipient))))); }
            catch(JsonProcessingException failure) { throw new IllegalStateException("催办事件保存失败",failure); }
            sent++;
        }
        return sent;
    }
}
