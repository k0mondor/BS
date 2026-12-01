package com.bs.approval.domain.travel;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TravelStore {
    boolean activeDepartment(long departmentId);
    void create(String id, long ownerId, long departmentId, TravelDraft draft);
    Optional<Detail> findOwned(String id, long ownerId);
    boolean update(String id, long ownerId, long expectedVersion, TravelDraft draft);
    boolean delete(String id, long ownerId, long expectedVersion);
    List<Summary> listOwned(long ownerId, String status, int offset, int limit);

    record Detail(String id, String number, String status, long version, String departmentId,
            TravelDraft draft, Instant createdAt, Instant updatedAt, Instant submittedAt, Instant endedAt, String originalApplicationId) {}

    record Summary(String id, String number, String title, String status, Long budgetCents,
            long version, Instant createdAt, Instant updatedAt) {}
}
