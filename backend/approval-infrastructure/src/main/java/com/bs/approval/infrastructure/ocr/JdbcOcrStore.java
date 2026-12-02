package com.bs.approval.infrastructure.ocr;

import com.bs.approval.domain.ocr.OcrStore;
import com.bs.approval.domain.travel.TravelFailure;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;

@Repository @Profile("mysql")
public class JdbcOcrStore implements OcrStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public JdbcOcrStore(JdbcTemplate jdbc,ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    public Optional<Job> request(long owner,String key) { return jdbc.query("SELECT * FROM receipt_ocr_job WHERE owner_id=? AND request_key=?",this::map,owner,key).stream().findFirst(); }
    public Optional<Job> find(String id) { return jdbc.query("SELECT * FROM receipt_ocr_job WHERE id=?",this::map,id).stream().findFirst(); }
    public Job lock(String id) { return jdbc.query("SELECT * FROM receipt_ocr_job WHERE id=? FOR UPDATE",this::map,id).stream().findFirst().orElseThrow(()->new TravelFailure(TravelFailure.Kind.NOT_FOUND,"识别任务不存在")); }
    public Job create(String id,String app,String attachment,long owner,String key,String hash,String sha,String mime) {
        jdbc.update("""
            INSERT INTO receipt_ocr_job(id,application_id,attachment_id,owner_id,request_key,request_hash,content_sha256,content_type)
            VALUES(?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE id=id
            """,id,app,attachment,owner,key,hash,sha,mime);
        // 唯一键冲突后使用当前读，不能依赖较早的 RR 快照。
        return jdbc.query("SELECT * FROM receipt_ocr_job WHERE owner_id=? AND request_key=? FOR UPDATE",this::map,owner,key).getFirst();
    }
    public int count(String app) { return jdbc.queryForObject("SELECT COUNT(*) FROM receipt_ocr_job WHERE application_id=?",Integer.class,app); }
    public void confirm(String id,String key,String hash,long version,ConfirmedFields fields) {
        jdbc.update("UPDATE receipt_ocr_job SET confirmation_key=?,confirmation_hash=?,confirmed_version=?,confirmed_json=?,confirmed_at=UTC_TIMESTAMP(6) WHERE id=?",key,hash,version,write(fields),id);
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW,isolation=Isolation.READ_COMMITTED,timeout=5)
    public Optional<Claim> claim(int lease,int maxAttempts) {
        var rows=due("PROCESSING"); if(rows.isEmpty()) rows=due("PENDING");
        if(rows.isEmpty()) return Optional.empty();
        var claim=rows.getFirst();
        if(claim.attempt()>maxAttempts) {
            jdbc.update("UPDATE receipt_ocr_job SET status='FAILED',last_error='ATTEMPTS_EXHAUSTED',lease_token=NULL,lease_until=NULL WHERE id=?",claim.id());
            return Optional.empty();
        }
        jdbc.update("""
            UPDATE receipt_ocr_job SET status='PROCESSING',attempts=attempts+1,lease_token=?,
            lease_until=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)),available_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)) WHERE id=?
            """,claim.token(),lease,lease,claim.id());
        return Optional.of(claim);
    }
    private List<Claim> due(String status) {
        return jdbc.query("SELECT * FROM receipt_ocr_job FORCE INDEX(idx_ocr_poll) WHERE status=? AND available_at<=UTC_TIMESTAMP(6) ORDER BY available_at,id LIMIT 1 FOR UPDATE SKIP LOCKED",
            (rs,n)->new Claim(rs.getString("id"),rs.getString("attachment_id"),rs.getString("content_sha256"),rs.getString("content_type"),UUID.randomUUID().toString(),rs.getInt("attempts")+1),status);
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW,timeout=5)
    public boolean complete(Claim c,Recognition r) {
        return jdbc.update("""
            UPDATE receipt_ocr_job SET status='SUCCEEDED',result_json=?,completed_at=UTC_TIMESTAMP(6),last_error=NULL,lease_token=NULL,lease_until=NULL
            WHERE id=? AND status='PROCESSING' AND lease_token=? AND lease_until>UTC_TIMESTAMP(6)
            """,write(r),c.id(),c.token())==1;
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW,timeout=5)
    public boolean fail(Claim c,boolean terminal,String code,int delay) {
        if(!code.matches("[A-Z0-9_]{1,64}") || delay<0) throw new IllegalArgumentException("Invalid OCR failure");
        return jdbc.update("""
            UPDATE receipt_ocr_job SET status=?,last_error=?,lease_token=NULL,lease_until=NULL,available_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6))
            WHERE id=? AND status='PROCESSING' AND lease_token=? AND lease_until>UTC_TIMESTAMP(6)
            """,terminal?"FAILED":"PENDING",code,delay,c.id(),c.token())==1;
    }
    private Job map(ResultSet rs,int row) throws SQLException {
        String body=rs.getString("result_json"); Recognition result=null;
        if(body!=null) try { result=json.readValue(body,Recognition.class); } catch(java.io.IOException e) { throw new IllegalStateException("Invalid stored OCR result",e); }
        return new Job(rs.getString("id"),rs.getString("application_id"),rs.getString("attachment_id"),rs.getLong("owner_id"),rs.getString("request_hash"),rs.getString("status"),rs.getInt("attempts"),rs.getString("last_error"),result,
                rs.getString("confirmation_key"),rs.getString("confirmation_hash"),rs.getObject("confirmed_version",Long.class));
    }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch(java.io.IOException e) { throw new IllegalArgumentException("Invalid OCR result",e); } }
}
