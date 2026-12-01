package com.bs.approval.infrastructure.query;

import com.bs.approval.domain.query.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("mysql")
public class JdbcQueryStore implements QueryStore {
    private final JdbcTemplate jdbc;
    public JdbcQueryStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Optional<String> managedDepartment(long actor,long department) {
        return jdbc.query("""
                SELECT name FROM department WHERE id=? AND manager_user_id=? AND status='ACTIVE'
                """,(rs,row)->rs.getString(1),department,actor).stream().findFirst();
    }
    @Override public List<Row> personalApplications(long actor,ApplicationQuery.Filter filter,int offset,int limit) {
        var condition = condition(ApplicationQuery.Scope.PERSONAL,actor,filter);
        condition.args().add(limit); condition.args().add(offset);
        return jdbc.query("SELECT a.* FROM approval_application a WHERE " + condition.sql()
                + " ORDER BY a.updated_at DESC,a.id DESC LIMIT ? OFFSET ?",(rs,row)->new Row(rs.getString("id"),
                rs.getString("application_type"),rs.getString("application_number"),rs.getString("title"),rs.getString("status"),
                rs.getLong("version"),rs.getObject("budget_cents",Long.class),instant(rs,"created_at"),instant(rs,"submitted_at"),
                rs.getString("original_application_id")),condition.args().toArray());
    }
    @Override public List<Bucket> buckets(ApplicationQuery.Scope scope,long subject,ApplicationQuery.Filter filter) {
        var condition = condition(scope,subject,filter);
        return jdbc.query("""
                SELECT a.application_type,a.status,COUNT(*) AS count,
                COALESCE(SUM(CASE WHEN a.status='APPROVED' THEN a.budget_cents ELSE 0 END),0) AS amount
                FROM approval_application a WHERE
                """ + condition.sql() + " GROUP BY a.application_type,a.status ORDER BY a.application_type,a.status",
                (rs,row)->new Bucket(rs.getString(1),rs.getString(2),rs.getLong(3),rs.getBigDecimal(4).toBigIntegerExact().toString()),condition.args().toArray());
    }
    @Override public List<Daily> daily(ApplicationQuery.Scope scope,long subject,ApplicationQuery.Filter filter) {
        var condition = condition(scope,subject,filter);
        // 只对已缩小范围的数据分组；+8 小时不依赖服务器的时区表安装。
        return jdbc.query("""
                SELECT DATE(TIMESTAMPADD(HOUR,8,a.submitted_at)) AS day,a.application_type,COUNT(*) AS count,
                COALESCE(SUM(CASE WHEN a.status='APPROVED' THEN a.budget_cents ELSE 0 END),0) AS amount
                FROM approval_application a WHERE
                """ + condition.sql() + " GROUP BY day,a.application_type ORDER BY day,a.application_type",
                (rs,row)->new Daily(rs.getString(1),rs.getString(2),rs.getLong(3),rs.getBigDecimal(4).toBigIntegerExact().toString()),condition.args().toArray());
    }
    @Override public TaskCounts tasks(long actor,ApplicationQuery.Filter filter) {
        var condition = filters(filter);
        var args = new ArrayList<Object>(); args.add(actor); args.addAll(condition.args());
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(t.status='PENDING' AND a.status='IN_REVIEW'),0),
                COALESCE(SUM(t.status IN ('APPROVED','REJECTED')),0),COALESCE(SUM(t.status='CANCELLED'),0)
                FROM approval_task t JOIN approval_application a ON a.id=t.application_id
                WHERE t.approver_id=? AND EXISTS (SELECT 1 FROM user_role ur JOIN `role` r ON r.id=ur.role_id
                WHERE ur.user_id=t.approver_id AND r.role_code=t.role_code AND r.status='ACTIVE')
                """ + condition.sql(),(rs,row)->new TaskCounts(rs.getLong(1),rs.getLong(2),rs.getLong(3)),args.toArray());
    }
    @Override public long allTimeDrafts(long actor,String type) {
        return type == null ? jdbc.queryForObject("SELECT COUNT(*) FROM approval_application WHERE owner_id=? AND status='DRAFT'",Long.class,actor)
                : jdbc.queryForObject("SELECT COUNT(*) FROM approval_application WHERE owner_id=? AND status='DRAFT' AND application_type=?",Long.class,actor,type);
    }

    private static Condition condition(ApplicationQuery.Scope scope,long subject,ApplicationQuery.Filter filter) {
        var filters = filters(filter);
        var args = new ArrayList<Object>(); args.add(subject); args.addAll(filters.args());
        return new Condition((scope == ApplicationQuery.Scope.PERSONAL ? "a.owner_id=?" : "a.department_id=?") + filters.sql(),args);
    }
    private static Condition filters(ApplicationQuery.Filter filter) {
        var sql = new StringBuilder(); var args = new ArrayList<Object>();
        if (filter.type() != null) { sql.append(" AND a.application_type=?"); args.add(filter.type()); }
        if (filter.status() != null) { sql.append(" AND a.status=?"); args.add(filter.status()); }
        if (filter.from() != null) {
            String column = filter.dateBy() == ApplicationQuery.DateBy.CREATED ? "a.created_at" : "a.submitted_at";
            sql.append(" AND ").append(column).append(">=? AND ").append(column).append("<?");
            args.add(filter.startUtc()); args.add(filter.endUtc());
        }
        if (filter.keyword() != null) {
            // ! 是明确的 LIKE 转义符；用户的 % 和 _ 按字面匹配，全部通过绑定参数。
            String value = "%" + filter.keyword().replace("!","!!").replace("%","!%").replace("_","!_") + "%";
            sql.append(" AND (a.title LIKE ? ESCAPE '!' OR a.application_number LIKE ? ESCAPE '!')"); args.add(value); args.add(value);
        }
        return new Condition(sql.toString(),args);
    }
    private record Condition(String sql,List<Object> args) {}
    private static Instant instant(ResultSet rs,String column) throws SQLException {
        var value=rs.getObject(column,LocalDateTime.class); return value==null?null:value.toInstant(ZoneOffset.UTC);
    }
}
