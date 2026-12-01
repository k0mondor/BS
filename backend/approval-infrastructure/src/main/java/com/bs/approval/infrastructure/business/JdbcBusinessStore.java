package com.bs.approval.infrastructure.business;

import com.bs.approval.domain.business.*;
import com.bs.approval.domain.travel.TravelFailure;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcBusinessStore implements BusinessStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public JdbcBusinessStore(JdbcTemplate jdbc,ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    @Override public Optional<Header> accessible(String id,long actor) {
        return jdbc.query("""
                SELECT a.* FROM approval_application a WHERE a.id=? AND (a.owner_id=? OR
                (a.status<>'DRAFT' AND EXISTS(SELECT 1 FROM approval_task t WHERE t.application_id=a.id AND (t.approver_id=? OR EXISTS(SELECT 1 FROM approval_vote v WHERE v.task_id=t.id AND v.user_id=?) OR EXISTS(SELECT 1 FROM task_delegation d WHERE d.task_id=t.id AND d.from_user_id=?)))))
                """,(rs,row)->header(rs),id,actor,actor,actor,actor).stream().findFirst();
    }
    @Override public Header lockOwned(String id,long owner) {
        return jdbc.query("SELECT * FROM approval_application WHERE id=? AND owner_id=? FOR UPDATE",
                (rs,row)->header(rs),id,owner).stream().findFirst().orElseThrow(JdbcBusinessStore::notFound);
    }
    @Override public java.util.Set<String> accessibleIds(List<String> ids,long actor) {
        if(ids.isEmpty()) return java.util.Set.of();
        if(ids.size()>101) throw new IllegalArgumentException("授权检查数量超过限制");
        var args=new java.util.ArrayList<Object>(ids); args.add(actor); args.add(actor); args.add(actor); args.add(actor);
        String markers=String.join(",",java.util.Collections.nCopies(ids.size(),"?"));
        return java.util.Set.copyOf(jdbc.queryForList("SELECT a.id FROM approval_application a WHERE a.id IN ("+markers+") AND (a.owner_id=? OR (a.status<>'DRAFT' AND EXISTS (SELECT 1 FROM approval_task t WHERE t.application_id=a.id AND (t.approver_id=? OR EXISTS(SELECT 1 FROM approval_vote v WHERE v.task_id=t.id AND v.user_id=?) OR EXISTS(SELECT 1 FROM task_delegation d WHERE d.task_id=t.id AND d.from_user_id=?)))))",String.class,args.toArray()));
    }
    @Override public Detail detail(String id,Type type) {
        return jdbc.query("""
                SELECT a.*,d.body_json FROM approval_application a JOIN business_document d ON d.application_id=a.id
                WHERE a.id=? AND a.application_type=?
                """,(rs,row)->new Detail(header(rs),parse(rs.getString("body_json"),type)),id,type.name())
                .stream().findFirst().orElseThrow(JdbcBusinessStore::notFound);
    }
    @Override public void create(String id,Type type,long owner,long department,BusinessDraft draft) {
        jdbc.update("""
                INSERT INTO approval_application(id,application_number,application_type,owner_id,department_id,title,
                budget_cents,created_at,updated_at) VALUES (?,?,?,?,?,?,?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """,id,(type==Type.PURCHASE?"PO-":"RE-")+id,type.name(),owner,department,draft.title(),draft.totalCents());
        jdbc.update("INSERT INTO business_document(application_id,body_json,linked_application_id) VALUES (?,?,?)",
                id,serialize(draft),source(draft));
    }
    @Override public boolean update(String id,Type type,long owner,long version,BusinessDraft draft) {
        if(jdbc.update("""
                UPDATE approval_application SET title=?,budget_cents=?,version=version+1,updated_at=UTC_TIMESTAMP(6)
                WHERE id=? AND owner_id=? AND application_type=? AND status='DRAFT' AND version=?
                """,draft.title(),draft.totalCents(),id,owner,type.name(),version)!=1) return false;
        jdbc.update("UPDATE business_document SET body_json=?,linked_application_id=? WHERE application_id=?",serialize(draft),source(draft),id);
        return true;
    }
    @Override public boolean delete(String id,Type type,long owner,long version) {
        return jdbc.update("DELETE FROM approval_application WHERE id=? AND owner_id=? AND application_type=? AND status='DRAFT' AND version=?",
                id,owner,type.name(),version)==1;
    }
    @Override public List<Header> list(long owner,Type type,String status,int offset,int limit) {
        String sql="SELECT * FROM approval_application WHERE owner_id=? AND application_type=?";
        String order=" ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?";
        return status==null?jdbc.query(sql+order,(rs,row)->header(rs),owner,type.name(),limit,offset)
                :jdbc.query(sql+" AND status=?"+order,(rs,row)->header(rs),owner,type.name(),status,limit,offset);
    }
    @Override public Optional<String> approvedSourceSnapshot(String id,long owner) {
        return jdbc.query("""
                SELECT s.business_json FROM approval_application a JOIN submission_snapshot s ON s.application_id=a.id
                WHERE a.id=? AND a.owner_id=? AND a.status='APPROVED' AND a.application_type IN ('TRAVEL','PURCHASE') FOR SHARE
                """,(rs,row)->rs.getString(1),id,owner).stream().findFirst();
    }
    private static String source(BusinessDraft draft) { return draft instanceof ReimbursementDraft r?r.linkedApplicationId():null; }
    private String serialize(BusinessDraft draft) {
        try { return json.writeValueAsString(draft); }
        catch(JsonProcessingException failure) { throw new IllegalStateException("业务正文序列化失败",failure); }
    }
    private BusinessDraft parse(String data,Type type) {
        try { return type==Type.PURCHASE?json.readValue(data,PurchaseDraft.class):json.readValue(data,ReimbursementDraft.class); }
        catch(JsonProcessingException failure) { throw new IllegalStateException("业务正文读取失败",failure); }
    }
    private static Header header(ResultSet rs) throws SQLException {
        return new Header(rs.getString("id"),rs.getString("application_type"),rs.getString("application_number"),rs.getString("status"),
                rs.getLong("version"),rs.getLong("owner_id"),rs.getLong("department_id"),rs.getString("title"),rs.getObject("budget_cents",Long.class),
                instant(rs,"created_at"),instant(rs,"updated_at"),instant(rs,"submitted_at"),instant(rs,"ended_at"),rs.getString("original_application_id"));
    }
    private static Instant instant(ResultSet rs,String name) throws SQLException {
        var value=rs.getObject(name,LocalDateTime.class); return value==null?null:value.toInstant(ZoneOffset.UTC);
    }
    private static TravelFailure notFound() { return new TravelFailure(TravelFailure.Kind.NOT_FOUND,"申请不存在"); }
}
