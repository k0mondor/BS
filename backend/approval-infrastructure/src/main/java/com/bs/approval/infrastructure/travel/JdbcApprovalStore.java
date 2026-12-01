package com.bs.approval.infrastructure.travel;

import com.bs.approval.domain.travel.ApprovalRules;
import com.bs.approval.domain.travel.ApprovalStore;
import com.bs.approval.domain.travel.TravelFailure;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 命令方法在应用层事务中运行；申请锁始终先于任务锁。 */
@Repository
@Profile("mysql")
public class JdbcApprovalStore implements ApprovalStore {
    private static final String TASK_COLUMNS = "id,application_id,sequence_no,role_code,approver_id,status,version,decision_mode,participant_ids";
    private static final String TASK_VIEW = """
            SELECT t.*,a.application_type,a.application_number,a.title,a.status AS application_status,a.version AS application_version
            FROM approval_task t JOIN approval_application a ON a.id=t.application_id
            """;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public JdbcApprovalStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Task> assignedTask(String taskId, long actorId) {
        return jdbc.query("SELECT " + TASK_COLUMNS + " FROM approval_task t WHERE id=? AND (approver_id=? OR EXISTS(SELECT 1 FROM approval_vote v WHERE v.task_id=t.id AND v.user_id=?))",
                (rs, row) -> task(rs), taskId, actorId,actorId).stream().findFirst();
    }

    @Override
    public boolean ownedApplication(String id, long actorId) {
        return !jdbc.queryForList("SELECT id FROM approval_application WHERE id=? AND owner_id=?", String.class, id, actorId).isEmpty();
    }

    @Override
    public Optional<Task> followingTask(Task current) {
        return jdbc.query("SELECT " + TASK_COLUMNS + " FROM approval_task WHERE application_id=? AND sequence_no=?",
                (rs, row) -> task(rs), current.applicationId(), current.sequence() + 1).stream().findFirst();
    }

    @Override
    public void lockApprover(Task task) {
        for (long member : new java.util.TreeSet<>(task.participants())) {
            var people=jdbc.queryForList("SELECT status FROM user_account WHERE id=? FOR SHARE",String.class,member);
            var roles=jdbc.queryForList("""
                    SELECT r.role_code FROM user_role ur JOIN `role` r ON r.id=ur.role_id
                    WHERE ur.user_id=? AND r.status='ACTIVE' FOR SHARE
                    """,String.class,member);
            if(people.isEmpty() || !"ACTIVE".equals(people.getFirst()) || !roles.contains(task.roleCode())) {
                throw ApprovalRules.conflict("下一节点审批人已停用或失去岗位授权，请先处理人员配置");
            }
        }
    }

    @Override
    public Optional<Result> claim(long actorId, Action action, String key, String hash) {
        byte[] keyBytes = key.getBytes(StandardCharsets.US_ASCII);
        jdbc.update("""
                INSERT INTO approval_operation(user_id,operation,idempotency_key,payload_hash)
                VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE idempotency_key=idempotency_key
                """, actorId, action.name(), keyBytes, hash);
        return jdbc.query("""
                SELECT payload_hash,result_json FROM approval_operation
                WHERE user_id=? AND operation=? AND idempotency_key=? FOR UPDATE
                """, (rs, row) -> {
                    if (!hash.equals(rs.getString(1))) throw ApprovalRules.conflict("同一幂等键不能用于不同请求内容");
                    return rs.getString(2) == null ? Optional.<Result>empty() : Optional.of(deserialize(rs.getString(2)));
                }, actorId, action.name(), keyBytes).getFirst();
    }

    @Override
    public Application lockApplication(String id) {
        return jdbc.query("SELECT id,owner_id,status,version FROM approval_application WHERE id=? FOR UPDATE",
                (rs, row) -> new Application(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getLong(4)), id)
                .stream().findFirst().orElseThrow(() -> new TravelFailure(TravelFailure.Kind.NOT_FOUND, "申请不存在"));
    }

    @Override
    public List<Task> lockTasks(String applicationId) {
        return jdbc.query("SELECT " + TASK_COLUMNS + " FROM approval_task WHERE application_id=? ORDER BY sequence_no FOR UPDATE",
                (rs, row) -> task(rs), applicationId);
    }

    @Override
    public void finishTask(Task task, long actorId, Action action, String comment) {
        if(!task.participants().contains(actorId)) throw ApprovalRules.conflict("不属于当前审批组");
        String status = action == Action.APPROVE ? "APPROVED" : "REJECTED";
        requireChanged(jdbc.update("""
                UPDATE approval_task SET status=?,version=version+1,completed_at=UTC_TIMESTAMP(6),comment=?
                WHERE id=? AND status='PENDING' AND version=?
                """, status, comment, task.id(), task.version()));
    }

    @Override public void bumpPending(Task task) {
        requireChanged(jdbc.update("UPDATE approval_task SET version=version+1 WHERE id=? AND status='PENDING' AND version=?",task.id(),task.version()));
    }

    @Override
    public void activate(Task task) {
        requireChanged(jdbc.update("""
                UPDATE approval_task SET status='PENDING',version=version+1,activated_at=UTC_TIMESTAMP(6)
                WHERE id=? AND status='WAITING' AND version=?
                """, task.id(), task.version()));
    }

    @Override
    public void cancelUnfinished(String applicationId) {
        jdbc.update("""
                UPDATE approval_task SET status='CANCELLED',version=version+1,completed_at=UTC_TIMESTAMP(6)
                WHERE application_id=? AND status IN ('PENDING','WAITING')
                """, applicationId);
    }

    @Override
    public void changeApplication(Application application, String nextStatus) {
        requireChanged(jdbc.update("""
                UPDATE approval_application SET status=?,version=version+1,updated_at=UTC_TIMESTAMP(6),
                ended_at=CASE WHEN ?='IN_REVIEW' THEN NULL ELSE UTC_TIMESTAMP(6) END
                WHERE id=? AND status='IN_REVIEW' AND version=?
                """, nextStatus, nextStatus, application.id(), application.version()));
    }

    @Override
    public void history(Application application, String taskId, long actorId, String actorName, Action action,
            String comment, String nextStatus) {
        jdbc.update("""
                INSERT INTO approval_history(application_id,task_id,actor_id,actor_name,action,comment,after_status,application_version)
                VALUES (?,?,?,?,?,?,?,?)
                """, application.id(), taskId, actorId, actorName, action.name(), comment, nextStatus, application.version() + 1);
    }

    @Override
    public void notify(long recipientId, String applicationId, String eventType, String eventKey) {
        jdbc.update("""
                INSERT INTO user_notification(id,recipient_id,application_id,event_type,event_key) VALUES (?,?,?,?,?)
                """, UUID.randomUUID().toString(), recipientId, applicationId, eventType, eventKey);
    }

    @Override
    public void event(Action action, Result result, List<String> recipients) {
        var payload = new EventPayload(1, action.name(), result, recipients);
        jdbc.update("""
                INSERT INTO business_outbox(id,application_id,event_type,event_key,payload_json) VALUES (?,?,?,?,?)
                """, result.operationId(), result.applicationId(), "APPROVAL_" + action.name(), result.operationId(), serialize(payload));
    }

    @Override
    public void complete(long actorId, Action action, String key, Result result) {
        requireChanged(jdbc.update("""
                UPDATE approval_operation SET result_json=? WHERE user_id=? AND operation=? AND idempotency_key=? AND result_json IS NULL
                """, serialize(result), actorId, action.name(), key.getBytes(StandardCharsets.US_ASCII)));
    }

    @Override
    public List<TaskView> tasks(long actorId, String box, int offset, int limit) {
        String voteStatus=switch(box) { case "PENDING"->"v.status='PENDING'"; case "DONE"->"v.status IN ('APPROVED','REJECTED')"; case "CANCELLED"->"v.status='CANCELLED'"; default->throw new IllegalArgumentException("无效任务分类"); };
        String singleStatus=switch(box) { case "PENDING"->"t.status='PENDING'"; case "DONE"->"t.status IN ('APPROVED','REJECTED')"; default->"t.status='CANCELLED'"; };
        String active="PENDING".equals(box)?" AND t.status='PENDING' AND a.status='IN_REVIEW'":"";
        return jdbc.query(TASK_VIEW+" WHERE ((t.decision_mode='SINGLE' AND t.approver_id=? AND "+singleStatus+") OR EXISTS(SELECT 1 FROM approval_vote v WHERE v.task_id=t.id AND v.user_id=? AND "+voteStatus+"))"+active+
                " ORDER BY COALESCE(t.completed_at,t.activated_at,t.created_at) DESC,t.id DESC LIMIT ? OFFSET ?",(rs,row)->view(rs),actorId,actorId,limit,offset);
    }

    @Override
    public Optional<TaskView> taskView(String id,long actorId) {
        return jdbc.query(TASK_VIEW+" WHERE t.id=? AND (t.approver_id=? OR EXISTS(SELECT 1 FROM approval_vote v WHERE v.task_id=t.id AND v.user_id=?) OR EXISTS(SELECT 1 FROM task_delegation d WHERE d.task_id=t.id AND d.from_user_id=?))",
                (rs,row)->view(rs),id,actorId,actorId,actorId).stream().findFirst();
    }

    @Override
    public List<History> history(String id, int offset, int limit) {
        return jdbc.query("""
                SELECT id,task_id,actor_id,actor_name,action,comment,after_status,application_version,created_at
                FROM approval_history WHERE application_id=? ORDER BY id LIMIT ? OFFSET ?
                """, (rs, row) -> new History(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getObject(8, Long.class), instant(rs, "created_at")), id, limit, offset);
    }

    @Override
    public List<Notification> notifications(long recipientId, boolean unreadOnly, int offset, int limit) {
        String filter = unreadOnly ? " AND n.read_at IS NULL" : "";
        return jdbc.query("""
                SELECT n.id,n.application_id,a.application_number,a.title,n.event_type,n.created_at,n.read_at,a.application_type
                FROM user_notification n JOIN approval_application a ON a.id=n.application_id
                WHERE n.recipient_id=?
                """ + filter + " ORDER BY n.created_at DESC,n.id DESC LIMIT ? OFFSET ?",
                (rs, row) -> new Notification(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), instant(rs, "created_at"), instant(rs, "read_at"),rs.getString("application_type")), recipientId, limit, offset);
    }

    @Override
    public long unreadCount(long recipientId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM user_notification WHERE recipient_id=? AND read_at IS NULL", Long.class, recipientId);
    }

    @Override
    public Instant markRead(String id, long recipientId) {
        jdbc.update("UPDATE user_notification SET read_at=UTC_TIMESTAMP(6) WHERE id=? AND recipient_id=? AND read_at IS NULL", id, recipientId);
        return jdbc.query("SELECT read_at FROM user_notification WHERE id=? AND recipient_id=? FOR SHARE",
                (rs, row) -> instant(rs, "read_at"), id, recipientId).stream().findFirst().orElseThrow(() ->
                new TravelFailure(TravelFailure.Kind.NOT_FOUND, "通知不存在"));
    }

    private Task task(ResultSet rs) throws SQLException {
        return new Task(rs.getString("id"), rs.getString("application_id"), rs.getInt("sequence_no"),
                rs.getString("role_code"), rs.getLong("approver_id"), rs.getString("status"), rs.getLong("version"),
                rs.getString("decision_mode"),participants(rs));
    }

    private java.util.Set<Long> participants(ResultSet rs) throws SQLException {
        if(rs.getString("participant_ids")==null) return java.util.Set.of(rs.getLong("approver_id"));
        try { return java.util.Set.copyOf(java.util.Arrays.asList(json.readValue(rs.getString("participant_ids"),Long[].class))); }
        catch(JsonProcessingException failure) { throw new IllegalStateException("审批人快照无效",failure); }
    }

    private static TaskView view(ResultSet rs) throws SQLException {
        return new TaskView(rs.getString("id"), rs.getString("application_id"), rs.getString("application_number"),
                rs.getString("title"), rs.getString("role_code"), rs.getInt("sequence_no"), rs.getString("status"), rs.getLong("version"),
                rs.getString("application_status"), rs.getLong("application_version"), instant(rs, "activated_at"),
                instant(rs, "completed_at"), rs.getString("comment"),rs.getString("application_type"),rs.getString("decision_mode"));
    }

    private static Instant instant(ResultSet rs, String name) throws SQLException {
        var value = rs.getObject(name, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static void requireChanged(int count) {
        if (count != 1) throw ApprovalRules.conflict("办理状态或版本已变化");
    }

    private String serialize(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("办理结果序列化失败", failure); }
    }

    private Result deserialize(String value) {
        try { return json.readValue(value, Result.class); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("持久办理结果格式无效", failure); }
    }

    private record EventPayload(int schemaVersion, String action, Result result, List<String> recipients) {}
}
