package com.bs.approval.infrastructure.travel;

import com.bs.approval.domain.travel.TravelDraft;
import com.bs.approval.domain.travel.TravelStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 写操作由应用层事务包围，主记录更新成功后才写明细。 */
@Repository
@Profile("mysql")
public class JdbcTravelStore implements TravelStore {
    private final JdbcTemplate jdbc;

    public JdbcTravelStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public boolean activeDepartment(long departmentId) {
        return !jdbc.queryForList("SELECT id FROM department WHERE id=? AND status='ACTIVE' FOR SHARE",
                Long.class, departmentId).isEmpty();
    }

    @Override
    public void create(String id, long ownerId, long departmentId, TravelDraft draft) {
        jdbc.update("""
                INSERT INTO approval_application
                (id,application_number,application_type,owner_id,department_id,title,budget_cents,created_at,updated_at)
                VALUES (?,?,'TRAVEL',?,?,?,?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """, id, "TR-" + id, ownerId, departmentId, draft.title(), draft.budgetCents());
        jdbc.update("INSERT INTO travel_detail(application_id) VALUES (?)", id);
        updateDetail(id, draft);
    }

    @Override
    public Optional<Detail> findOwned(String id, long ownerId) {
        return jdbc.query("""
                SELECT a.*,d.departure,d.destination,d.start_at,d.end_at,d.purpose,d.companions,d.transport,d.notes
                FROM approval_application a JOIN travel_detail d ON d.application_id=a.id
                WHERE a.id=? AND a.owner_id=? AND a.application_type='TRAVEL'
                """, (rs, row) -> detail(rs), id, ownerId).stream().findFirst();
    }

    static Detail detail(ResultSet rs) throws SQLException {
        return new Detail(rs.getString("id"), rs.getString("application_number"),
                rs.getString("status"), rs.getLong("version"), rs.getString("department_id"),
                new TravelDraft(rs.getString("title"), rs.getString("departure"), rs.getString("destination"),
                        rs.getObject("start_at", LocalDateTime.class), rs.getObject("end_at", LocalDateTime.class),
                        rs.getString("purpose"), rs.getString("companions"), rs.getString("transport"),
                        rs.getObject("budget_cents", Long.class), rs.getString("notes")),
                instant(rs, "created_at"), instant(rs, "updated_at"),
                rs.getObject("submitted_at", LocalDateTime.class) == null ? null : instant(rs, "submitted_at"),
                rs.getObject("ended_at", LocalDateTime.class) == null ? null : instant(rs, "ended_at"), rs.getString("original_application_id"));
    }

    @Override
    public boolean update(String id, long ownerId, long expectedVersion, TravelDraft draft) {
        int changed = jdbc.update("""
                UPDATE approval_application SET title=?,budget_cents=?,version=version+1,updated_at=UTC_TIMESTAMP(6)
                WHERE id=? AND owner_id=? AND application_type='TRAVEL' AND status='DRAFT' AND version=?
                """, draft.title(), draft.budgetCents(), id, ownerId, expectedVersion);
        if (changed == 0) return false;
        updateDetail(id, draft);
        return true;
    }

    @Override
    public boolean delete(String id, long ownerId, long expectedVersion) {
        return jdbc.update("""
                DELETE FROM approval_application
                WHERE id=? AND owner_id=? AND application_type='TRAVEL' AND status='DRAFT' AND version=?
                """, id, ownerId, expectedVersion) == 1;
    }

    @Override
    public List<Summary> listOwned(long ownerId, String status, int offset, int limit) {
        String select = """
                SELECT id,application_number,title,status,budget_cents,version,created_at,updated_at
                FROM approval_application WHERE owner_id=? AND application_type='TRAVEL'
                """;
        String order = " ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?";
        org.springframework.jdbc.core.RowMapper<Summary> mapper = (rs, row) -> new Summary(
                rs.getString("id"), rs.getString("application_number"), rs.getString("title"), rs.getString("status"),
                rs.getObject("budget_cents", Long.class), rs.getLong("version"),
                instant(rs, "created_at"), instant(rs, "updated_at"));
        // 只有固定 SQL 片段参与拼接；所有调用者输入仍使用绑定参数。
        return status == null ? jdbc.query(select + order, mapper, ownerId, limit, offset)
                : jdbc.query(select + " AND status=?" + order, mapper, ownerId, status, limit, offset);
    }

    private void updateDetail(String id, TravelDraft draft) {
        jdbc.update("""
                UPDATE travel_detail SET departure=?,destination=?,start_at=?,end_at=?,purpose=?,companions=?,transport=?,notes=?
                WHERE application_id=?
                """, draft.departure(), draft.destination(), draft.startAt(), draft.endAt(), draft.purpose(),
                draft.companions(), draft.transport(), draft.notes(), id);
    }

    private static java.time.Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }
}
