package com.bs.approval.infrastructure.travel;

import com.bs.approval.domain.travel.Attachment;
import com.bs.approval.domain.travel.Digests;
import com.bs.approval.domain.travel.TravelFailure;
import com.bs.approval.domain.travel.TravelStore;
import com.bs.approval.domain.travel.WorkflowStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcWorkflowStore implements WorkflowStore {
    private static final String DETAIL_COLUMNS = """
            SELECT a.*,d.departure,d.destination,d.start_at,d.end_at,d.purpose,d.companions,d.transport,d.notes
            FROM approval_application a JOIN travel_detail d ON d.application_id=a.id
            """;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public JdbcWorkflowStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public TravelStore.Detail lockOwned(String id, long ownerId) {
        return jdbc.query(DETAIL_COLUMNS + " WHERE a.id=? AND a.owner_id=? AND a.application_type='TRAVEL' FOR UPDATE",
                (rs, row) -> JdbcTravelStore.detail(rs), id, ownerId).stream().findFirst().orElseThrow(() ->
                new TravelFailure(TravelFailure.Kind.NOT_FOUND, "申请不存在"));
    }

    @Override
    public Optional<TravelStore.Detail> accessible(String id, long userId) {
        return jdbc.query(DETAIL_COLUMNS + """
                WHERE a.id=? AND a.application_type='TRAVEL' AND (a.owner_id=? OR
                (a.status<>'DRAFT' AND EXISTS (SELECT 1 FROM approval_task t
                WHERE t.application_id=a.id AND t.approver_id=?)))
                """, (rs, row) -> JdbcTravelStore.detail(rs), id, userId, userId).stream().findFirst();
    }

    @Override
    public String departmentName(long departmentId) {
        return jdbc.queryForObject("SELECT name FROM department WHERE id=? FOR SHARE", String.class, departmentId);
    }

    @Override
    public List<Attachment> attachments(String applicationId) {
        return jdbc.query("""
                SELECT id,application_id,original_name,content_type,size_bytes,sha256 FROM application_attachment
                WHERE application_id=? AND deleted_at IS NULL ORDER BY id
                """, (rs, row) -> new Attachment(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getLong(5), rs.getString(6)), applicationId);
    }

    @Override
    public Optional<Attachment> attachment(String id) {
        return jdbc.query("""
                SELECT id,application_id,original_name,content_type,size_bytes,sha256 FROM application_attachment
                WHERE id=? AND application_id IS NOT NULL AND deleted_at IS NULL
                """, (rs, row) -> new Attachment(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getLong(5), rs.getString(6)), id).stream().findFirst();
    }

    @Override
    public void addAttachment(Attachment file, long ownerId) {
        jdbc.update("""
                INSERT INTO application_attachment(id,application_id,owner_id,original_name,content_type,size_bytes,sha256)
                VALUES (?,?,?,?,?,?,?)
                """, file.id(), file.applicationId(), ownerId, file.originalName(), file.contentType(), file.sizeBytes(), file.sha256());
    }

    @Override
    public void removeAttachment(String id) {
        jdbc.update("UPDATE application_attachment SET deleted_at=UTC_TIMESTAMP(6) WHERE id=?", id);
    }

    @Override
    public void bumpDraft(String id, long version) {
        if (jdbc.update("""
                UPDATE approval_application SET version=version+1,updated_at=UTC_TIMESTAMP(6)
                WHERE id=? AND status='DRAFT' AND version=?
                """, id, version) != 1) throw conflict("草稿版本或状态已变化");
    }

    @Override
    public List<String> garbageFiles(int limit) {
        return jdbc.queryForList("""
                SELECT id FROM application_attachment
                WHERE (deleted_at IS NOT NULL OR application_id IS NULL)
                AND created_at<UTC_TIMESTAMP(6)-INTERVAL 1 DAY ORDER BY id LIMIT ?
                """, String.class, limit);
    }

    @Override
    public void forgetGarbage(String id) {
        jdbc.update("DELETE FROM application_attachment WHERE id=? AND (deleted_at IS NOT NULL OR application_id IS NULL)", id);
    }

    @Override
    public Optional<Submitted> claim(long owner, String key, String hash, String applicationId) {
        // 唯一键领取同一用户的提交请求；并发副本在此等待，失败事务不保留半成品。
        jdbc.update("""
                INSERT INTO submission_idempotency(user_id,idempotency_key,payload_hash,application_id)
                VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE idempotency_key=idempotency_key
                """, owner, key.getBytes(StandardCharsets.US_ASCII), hash, applicationId);
        return jdbc.query("""
                SELECT payload_hash,application_id,result_version,first_task_id,node_count
                FROM submission_idempotency WHERE user_id=? AND idempotency_key=? FOR UPDATE
                """, (rs, row) -> {
                    if (!hash.equals(rs.getString(1))) throw conflict("同一幂等键不能用于不同请求");
                    Long version = rs.getObject(3, Long.class);
                    return version == null ? Optional.<Submitted>empty() : Optional.of(
                            new Submitted(rs.getString(2), version, "IN_REVIEW", rs.getString(4), rs.getInt(5)));
                }, owner, key.getBytes(StandardCharsets.US_ASCII)).getFirst();
    }

    @Override
    public Route resolveRoute(long ownerId, long departmentId, long budgetCents) {
        return resolve(ownerId,departmentId,budgetCents,false,false);
    }

    @Override public Route resolveBusinessRoute(long ownerId,long departmentId,long totalCents,boolean overBudget) {
        return resolve(ownerId,departmentId,totalCents,true,overBudget);
    }

    private Route resolve(long ownerId,long departmentId,long budgetCents,boolean financeRequired,boolean overBudget) {
        var rule = jdbc.query("""
                SELECT v.id,v.threshold_cents,v.finance_user_id,v.leader_user_id FROM current_travel_rule c
                JOIN travel_rule_version v ON v.id=c.version_id WHERE c.id=1 FOR SHARE
                """, (rs, row) -> new Rule(rs.getLong(1), rs.getLong(2), rs.getObject(3, Long.class), rs.getObject(4, Long.class)))
                .getFirst();
        Long manager = jdbc.queryForObject("SELECT manager_user_id FROM department WHERE id=? FOR SHARE", Long.class, departmentId);
        var roles = new ArrayList<String>(List.of("DEPARTMENT_MANAGER"));
        var selected = new ArrayList<Long>();
        selected.add(manager);
        if (financeRequired || budgetCents >= rule.threshold()) {
            roles.add("FINANCE_APPROVER"); selected.add(rule.finance());
        }
        if (overBudget || budgetCents >= rule.threshold()) {
            roles.add("COMPANY_LEADER"); selected.add(rule.leader());
        }
        var substituted = new ArrayList<Boolean>();
        for (int i = 0; i < selected.size(); i++) {
            Long original = selected.get(i);
            if (original == null) throw conflict("审批岗位未配置");
            boolean self = original == ownerId;
            substituted.add(self);
            if (self) {
                var replacements = jdbc.queryForList("""
                        SELECT substitute_user_id FROM travel_approver_substitute
                        WHERE rule_version=? AND original_user_id=? FOR SHARE
                        """, Long.class, rule.id(), original);
                if (replacements.isEmpty() || replacements.getFirst() == ownerId) throw conflict("自审岗位缺少有效替代人");
                selected.set(i, replacements.getFirst());
            }
        }
        // 同类授权记录按用户 ID 排序共享锁定，直到提交事务结束。
        var people = new java.util.HashMap<Long, Person>();
        var grantedRoles = new java.util.HashMap<Long, List<String>>();
        for (long id : new TreeSet<>(selected)) {
            var rows = jdbc.query("""
                    SELECT id,display_name,status FROM user_account WHERE id=? FOR SHARE
                    """, (rs, row) -> new Person(rs.getString(2), rs.getString(3)), id);
            if (rows.isEmpty() || !"ACTIVE".equals(rows.getFirst().status())) throw conflict("审批人已停用或不存在");
            people.put(id, rows.getFirst());
            grantedRoles.put(id, jdbc.queryForList("""
                    SELECT r.role_code FROM user_role ur JOIN `role` r ON r.id=ur.role_id
                    WHERE ur.user_id=? AND r.status='ACTIVE' FOR SHARE
                    """, String.class, id));
        }
        var nodes = new ArrayList<Node>();
        for (int i = 0; i < selected.size(); i++) {
            long id = selected.get(i);
            // 替代人也必须拥有该节点的有效岗位；重复人员的不同岗位节点保留，不自动合并。
            if (!grantedRoles.get(id).contains(roles.get(i))) throw conflict("审批人缺少有效岗位授权");
            nodes.add(new Node(i + 1, roles.get(i), Long.toString(id), people.get(id).name(), substituted.get(i)));
        }
        return new Route(Long.toString(rule.id()), rule.threshold(), List.copyOf(nodes));
    }

    @Override
    public Submitted submit(long owner, long departmentId, String ownerName, String departmentName,
            TravelStore.Detail draft, Route route, List<Attachment> attachments) {
        var business = new java.util.LinkedHashMap<String,Object>(Map.of("applicationId", draft.id(), "number", draft.number(), "submittedVersion", draft.version() + 1,
                "draft", draft.draft(), "owner", Map.of("id", Long.toString(owner), "displayName", ownerName),
                "department", Map.of("id", Long.toString(departmentId), "name", departmentName),
                "attachments", attachments, "durationDays", draft.draft().durationDays()));
        if (draft.originalApplicationId() != null) business.put("originalApplicationId", draft.originalApplicationId());
        return submitPrepared(owner,departmentId,ownerName,draft.id(),draft.version(),route,business,"TRAVEL_SUBMITTED");
    }

    @Override public Submitted submitPrepared(long owner,long departmentId,String ownerName,String id,
            long version,Route route,Object body,String eventType) {
        if (jdbc.update("""
                UPDATE approval_application SET status='IN_REVIEW',department_id=?,version=version+1,
                submitted_at=UTC_TIMESTAMP(6),updated_at=UTC_TIMESTAMP(6) WHERE id=? AND status='DRAFT' AND version=?
                """,departmentId,id,version)!=1) throw conflict("草稿版本或状态已变化");
        String business=serialize(body);
        String routeJson = serialize(route);
        String hash = Digests.sha256((business + "\n" + routeJson).getBytes(StandardCharsets.UTF_8));
        jdbc.update("""
                INSERT INTO submission_snapshot(application_id,rule_version,business_json,route_json,snapshot_hash)
                VALUES (?,?,?,?,?)
                """, id, Long.parseLong(route.ruleVersion()), business, routeJson, hash);
        String firstTask = null;
        for (Node node : route.nodes()) {
            String taskId = UUID.randomUUID().toString();
            if (node.sequence() == 1) firstTask = taskId;
            jdbc.update("""
                    INSERT INTO approval_task(id,application_id,sequence_no,role_code,approver_id,status,activated_at)
                    VALUES (?,?,?,?,?,?,CASE WHEN ?=1 THEN UTC_TIMESTAMP(6) ELSE NULL END)
                    """, taskId, id, node.sequence(), node.roleCode(), Long.parseLong(node.approverId()),
                    node.sequence() == 1 ? "PENDING" : "WAITING", node.sequence());
        }
        jdbc.update("""
                INSERT INTO approval_history(application_id,actor_id,actor_name,action,after_status,application_version)
                VALUES (?,?,?,'SUBMITTED','IN_REVIEW',?)
                """, id, owner, ownerName, version + 1);
        long firstApprover = Long.parseLong(route.nodes().getFirst().approverId());
        jdbc.update("""
                INSERT INTO user_notification(id,recipient_id,application_id,event_type,event_key) VALUES (?,?,?,'TASK_ASSIGNED',?)
                """, UUID.randomUUID().toString(), firstApprover, id, firstTask);
        jdbc.update("""
                INSERT INTO business_outbox(id,application_id,event_type,payload_json) VALUES (?,?,?,?)
                """, UUID.randomUUID().toString(), id, eventType, serialize(Map.of("schemaVersion", 1, "applicationId", id,
                        "firstTaskId", firstTask, "recipientId", Long.toString(firstApprover))));
        return new Submitted(id, version + 1, "IN_REVIEW", firstTask, route.nodes().size());
    }

    @Override
    public void complete(long owner, String key, Submitted result) {
        jdbc.update("""
                UPDATE submission_idempotency SET result_version=?,first_task_id=?,node_count=?
                WHERE user_id=? AND idempotency_key=?
                """, result.version(), result.firstTaskId(), result.nodeCount(), owner, key.getBytes(StandardCharsets.US_ASCII));
    }

    @Override
    public Optional<Snapshot> snapshot(String id) {
        return jdbc.query("""
                SELECT application_id,rule_version,business_json,route_json,snapshot_hash FROM submission_snapshot
                WHERE application_id=?
                """, (rs, row) -> new Snapshot(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)), id)
                .stream().findFirst();
    }

    private String serialize(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("提交快照序列化失败", failure); }
    }

    private static TravelFailure conflict(String message) { return new TravelFailure(TravelFailure.Kind.CONFLICT, message); }
    private record Rule(long id, long threshold, Long finance, Long leader) {}
    private record Person(String name, String status) {}
}
