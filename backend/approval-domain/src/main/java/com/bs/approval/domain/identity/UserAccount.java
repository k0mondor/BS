package com.bs.approval.domain.identity;

import java.util.Set;

/** 内部账号模型，包含密码哈希，不可直接作为 HTTP 响应返回。 */
public record UserAccount(
        long id, String username, String emailNormalized, String displayName,
        String passwordHash, Long requestedDepartmentId, Long departmentId,
        AccountStatus status, long authVersion, Set<String> roleCodes) {
    public UserAccount {
        roleCodes = Set.copyOf(roleCodes);
    }

    @Override
    public String toString() {
        return "UserAccount[id=" + id + ", username=" + username + ", status=" + status + "]";
    }
}
