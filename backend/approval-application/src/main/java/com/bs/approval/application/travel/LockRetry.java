package com.bs.approval.application.travel;

import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/** 仅重试 MySQL 死锁／锁等待超时；连接中断等结果不确定错误交给原幂等键查询或重试。 */
public final class LockRetry {
    private LockRetry() {}

    public static <T> T run(Supplier<T> attempt) {
        for (int number = 0; ; number++) {
            try { return attempt.get(); }
            catch (RuntimeException failure) {
                if (number >= 2 || Thread.currentThread().isInterrupted() || !lockFailure(failure)) throw failure;
                LockSupport.parkNanos(ThreadLocalRandom.current().nextLong(20, 61) * 1_000_000L);
                if (Thread.currentThread().isInterrupted()) throw failure;
            }
        }
    }

    private static boolean lockFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && (sql.getErrorCode() == 1213 || sql.getErrorCode() == 1205)) return true;
        }
        return false;
    }
}
