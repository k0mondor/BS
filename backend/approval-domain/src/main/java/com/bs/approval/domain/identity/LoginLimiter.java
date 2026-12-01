package com.bs.approval.domain.identity;

/** 在密码计算和登录事务之前执行。所有尝试计数，成功登录不重置额度。 */
public interface LoginLimiter {
    void check(String username, String address);

    final class Limited extends RuntimeException {
        private final long retryAfter;
        public Limited(long retryAfter) { this.retryAfter = retryAfter; }
        public long retryAfter() { return retryAfter; }
    }
    final class Unavailable extends RuntimeException {}
}
