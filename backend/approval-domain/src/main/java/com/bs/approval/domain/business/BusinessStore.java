package com.bs.approval.domain.business;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface BusinessStore {
    enum Type { PURCHASE, REIMBURSEMENT }
    record Header(String id,String type,String number,String status,long version,long ownerId,long departmentId,
            String title,Long totalCents,Instant createdAt,Instant updatedAt,Instant submittedAt,Instant endedAt,String originalApplicationId) {}
    record Detail(Header application,BusinessDraft draft) {}
    Optional<Header> accessible(String id,long actor);
    java.util.Set<String> accessibleIds(List<String> ids,long actor);
    Header lockOwned(String id,long owner);
    Detail detail(String id,Type type);
    void create(String id,Type type,long owner,long department,BusinessDraft draft);
    boolean update(String id,Type type,long owner,long version,BusinessDraft draft);
    boolean delete(String id,Type type,long owner,long version);
    List<Header> list(long owner,Type type,String status,int offset,int limit);
    Optional<String> approvedSourceSnapshot(String id,long owner);
}
