package com.bs.approval.domain.identity;

import java.util.List;

public interface RegistrationStore {
    long createPending(String username, String email, String displayName, String passwordHash, long requestedDepartment);
    void confirmDepartment(long actorId, long userId, long departmentId, String reason);
    List<Department> activeDepartments();
    List<PendingUser> pendingUsers(int offset, int limit);

    record Department(String id, String name) {}
    record PendingUser(String id, String username, String displayName, String requestedDepartmentId) {}
}
