package com.bs.approval.infrastructure.travel;

import com.bs.approval.domain.travel.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcDelegationStore implements DelegationStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public JdbcDelegationStore(JdbcTemplate jdbc,ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    @Override public Optional<Result> claim(long actor,String key,String digest) {
        var bytes=key.getBytes(StandardCharsets.US_ASCII);
        jdbc.update("INSERT INTO task_delegation_request(user_id,idempotency_key,payload_hash) VALUES (?,?,?) ON DUPLICATE KEY UPDATE idempotency_key=idempotency_key",actor,bytes,digest);
        return jdbc.query("SELECT payload_hash,result_json FROM task_delegation_request WHERE user_id=? AND idempotency_key=? FOR UPDATE",(rs,row)-> {
            if(!digest.equals(rs.getString(1))) throw ApprovalRules.conflict("同一委托幂等键不能用于不同请求");
            try { return rs.getString(2)==null?Optional.<Result>empty():Optional.of(json.readValue(rs.getString(2),Result.class)); }
            catch(JsonProcessingException failure) { throw new IllegalStateException("委托结果读取失败",failure); }
        },actor,bytes).getFirst();
    }
    @Override public void validateTarget(ApprovalStore.Task task,long target) {
        var rows=jdbc.queryForList("SELECT u.department_id FROM user_account u JOIN department d ON d.id=u.department_id AND d.status='ACTIVE' WHERE u.id=? AND u.status='ACTIVE' FOR SHARE",Long.class,target);
        var roles=jdbc.queryForList("SELECT r.role_code FROM user_role ur JOIN `role` r ON r.id=ur.role_id WHERE ur.user_id=? AND r.status='ACTIVE' FOR SHARE",String.class,target);
        if(rows.isEmpty() || !roles.contains(task.roleCode()) || !roles.contains("EMPLOYEE")) throw ApprovalRules.conflict("受托人需为在用员工且具有对应审批岗位");
        if("DEPARTMENT_MANAGER".equals(task.roleCode())) {
            Long department=jdbc.queryForObject("SELECT department_id FROM approval_application WHERE id=?",Long.class,task.applicationId());
            if(!Objects.equals(department,rows.getFirst())) throw ApprovalRules.conflict("部门审批只能委托本部门成员");
        }
    }
    @Override public void transfer(ApprovalStore.Task task,long actor,long target,String reason,Result result) {
        if(jdbc.queryForObject("SELECT COUNT(*) FROM task_delegation WHERE task_id=?",Long.class,task.id())>=5) throw ApprovalRules.conflict("该节点委托次数已达上限");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM task_delegation WHERE task_id=? AND (from_user_id=? OR to_user_id=?)",Long.class,task.id(),target,target)>0) throw ApprovalRules.conflict("不允许循环委托");
        if(!"SINGLE".equals(task.mode())) {
            if(jdbc.update("UPDATE approval_vote SET status='CANCELLED',decided_at=UTC_TIMESTAMP(6),comment=? WHERE task_id=? AND user_id=? AND status='PENDING'",
                    "委托："+reason,task.id(),actor)!=1) throw ApprovalRules.conflict("已经表决，不能再委托");
            if(jdbc.queryForObject("SELECT COUNT(*) FROM approval_vote WHERE task_id=? AND user_id=?",Long.class,task.id(),target)>0) throw ApprovalRules.conflict("受托人已参与本节点");
            jdbc.update("INSERT INTO approval_vote(task_id,user_id) VALUES (?,?)",task.id(),target);
        }
        var participants=new TreeSet<>(task.participants()); participants.remove(actor); participants.add(target);
        if(jdbc.update("""
                UPDATE approval_task SET approver_id=CASE WHEN approver_id=? THEN ? ELSE approver_id END,
                participant_ids=?,version=version+1 WHERE id=? AND status='PENDING' AND version=?
                """,actor,target,serialize(participants),task.id(),task.version())!=1) throw ApprovalRules.conflict("任务已变化");
        jdbc.update("INSERT INTO task_delegation(id,task_id,from_user_id,to_user_id,reason,application_version,task_version) VALUES (?,?,?,?,?,?,?)",
                result.operationId(),task.id(),actor,target,reason,result.applicationVersion(),result.taskVersion());
        jdbc.update("""
                INSERT INTO approval_history(application_id,task_id,actor_id,actor_name,action,comment,after_status,application_version)
                SELECT ?,?,id,display_name,'DELEGATE',?,'IN_REVIEW',? FROM user_account WHERE id=?
                """,task.applicationId(),task.id(),reason,result.applicationVersion(),actor);
        jdbc.update("INSERT INTO business_outbox(id,application_id,event_type,event_key,payload_json) VALUES (?,?,'APPROVAL_DELEGATED',?,?)",
                result.operationId(),task.applicationId(),result.operationId(),serialize(Map.of("schemaVersion",1,"result",result,"reason",reason,"recipients",List.of(Long.toString(target)))));
    }
    @Override public void complete(long actor,String key,Result result) {
        if(jdbc.update("UPDATE task_delegation_request SET result_json=? WHERE user_id=? AND idempotency_key=? AND result_json IS NULL",serialize(result),actor,key.getBytes(StandardCharsets.US_ASCII))!=1) throw new IllegalStateException("委托结果保存失败");
    }
    @Override public List<Entry> history(String taskId) {
        return jdbc.query("SELECT * FROM task_delegation WHERE task_id=? ORDER BY created_at,id LIMIT 10",(rs,row)->new Entry(rs.getString("id"),
                rs.getString("from_user_id"),rs.getString("to_user_id"),rs.getString("reason"),rs.getLong("application_version"),rs.getLong("task_version"),rs.getTimestamp("created_at").toInstant()),taskId);
    }
    private String serialize(Object value) {
        try { return json.writeValueAsString(value); }
        catch(JsonProcessingException failure) { throw new IllegalStateException("委托保存失败",failure); }
    }
}
