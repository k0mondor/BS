package com.bs.approval;

import com.bs.approval.application.travel.LockRetry;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LockRetryTest {
    @Test
    void retriesOnlyKnownLockErrorsAndStopsAfterThreeAttempts() {
        var attempts = new AtomicInteger();
        assertEquals("done", LockRetry.run(() -> {
            int number = attempts.incrementAndGet();
            if (number < 3) throw new RuntimeException(new SQLException("test lock", "40001", number == 1 ? 1213 : 1205));
            return "done";
        }));
        assertEquals(3, attempts.get());
        attempts.set(0);
        assertThrows(RuntimeException.class, () -> LockRetry.run(() -> {
            attempts.incrementAndGet();
            throw new RuntimeException(new SQLException("test lock", "40001", 1213));
        }));
        assertEquals(3, attempts.get());
    }

    @Test
    void neverRetriesConnectionFailuresOrBusinessConflicts() {
        var attempts = new AtomicInteger();
        assertThrows(RuntimeException.class, () -> LockRetry.run(() -> {
            attempts.incrementAndGet();
            throw new RuntimeException(new SQLException("test connection", "08006", 0));
        }));
        assertEquals(1, attempts.get());
        attempts.set(0);
        assertThrows(IllegalArgumentException.class, () -> LockRetry.run(() -> {
            attempts.incrementAndGet();
            throw new IllegalArgumentException("test validation");
        }));
        assertEquals(1, attempts.get());
    }
}
