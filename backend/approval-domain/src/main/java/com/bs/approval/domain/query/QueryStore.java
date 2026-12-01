package com.bs.approval.domain.query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface QueryStore {
    record Row(String id,String type,String number,String title,String status,long version,Long amountCents,
               Instant createdAt,Instant submittedAt,String originalApplicationId) {}
    record Bucket(String type,String status,long count,String approvedAmountCents) {}
    record Daily(String date,String type,long count,String approvedAmountCents) {}
    record TaskCounts(long pending,long done,long cancelled) {}
    Optional<String> managedDepartment(long actorId,long departmentId);
    List<Row> personalApplications(long actorId,ApplicationQuery.Filter filter,int offset,int limit);
    List<Bucket> buckets(ApplicationQuery.Scope scope,long subjectId,ApplicationQuery.Filter filter);
    List<Daily> daily(ApplicationQuery.Scope scope,long subjectId,ApplicationQuery.Filter filter);
    TaskCounts tasks(long actorId,ApplicationQuery.Filter filter);
    long allTimeDrafts(long actorId,String type);
}
