package com.bs.approval.application.query;

import com.bs.approval.application.travel.TravelAccess;
import com.bs.approval.domain.identity.AccountStatus;
import com.bs.approval.domain.query.*;
import com.bs.approval.domain.query.ApplicationQuery.*;
import com.bs.approval.domain.travel.TravelFailure;
import java.time.*;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("mysql")
public class QueryService {
    private final TravelAccess access;
    private final QueryStore store;
    public QueryService(TravelAccess access,QueryStore store) { this.access=access; this.store=store; }

    @Transactional(readOnly=true,timeout=5)
    public Page applications(String session,String username,Filter filter,int page,int size) {
        if(page<1 || page>10000 || size<1 || size>100) throw ApplicationQuery.invalid("分页参数无效");
        var actor=access.reader(session,username);
        var rows=store.personalApplications(actor.id(),filter,(page-1)*size,size+1);
        return new Page(List.copyOf(rows.subList(0,Math.min(size,rows.size()))),page,size,rows.size()>size);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=5)
    public Statistics statistics(String session,String username,Scope scope,String type,LocalDate from,LocalDate to) {
        if(scope==null) throw ApplicationQuery.invalid("统计范围无效");
        LocalDate today=LocalDate.now(ZoneId.of("Asia/Shanghai"));
        var filter=new Filter(type,null,from==null && to==null?today.minusDays(29):from,
                from==null && to==null?today:to,null,DateBy.SUBMITTED);
        var actor=access.reader(session,username);
        long subject=actor.id(); String departmentName=null;
        if(scope==Scope.DEPARTMENT) {
            if(actor.status()!=AccountStatus.ACTIVE || actor.departmentId()==null || !actor.roleCodes().contains("DEPARTMENT_MANAGER")) throw forbidden();
            departmentName=store.managedDepartment(actor.id(),actor.departmentId()).orElseThrow(QueryService::forbidden);
            subject=actor.departmentId();
        }
        // 同一 RR 只读事务提供一份数据库快照，不跨请求缓存角色或数据权限。
        var buckets=store.buckets(scope,subject,filter);
        var daily=store.daily(scope,subject,filter);
        var tasks=scope==Scope.PERSONAL?store.tasks(actor.id(),filter):null;
        Long drafts=scope==Scope.PERSONAL?store.allTimeDrafts(actor.id(),type):null;
        return new Statistics(scope.name(),departmentName,filter.from(),filter.to(),"Asia/Shanghai",Instant.now(),
                "SUBMITTED_DATE_CURRENT_STATUS_APPROVED_AMOUNT_BY_TYPE",buckets,daily,tasks,drafts);
    }
    private static TravelFailure forbidden() { return new TravelFailure(TravelFailure.Kind.FORBIDDEN,"仅当前部门的在用负责人可查询部门汇总"); }
    public record Page(List<QueryStore.Row> items,int page,int size,boolean hasNext) {}
    public record Statistics(String scope,String departmentName,LocalDate from,LocalDate to,String timezone,Instant computedAt,
            String basis,List<QueryStore.Bucket> buckets,List<QueryStore.Daily> daily,QueryStore.TaskCounts tasks,Long allTimeDraftCount) {}
}
