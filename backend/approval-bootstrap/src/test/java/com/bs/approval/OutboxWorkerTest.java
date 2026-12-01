package com.bs.approval;

import com.bs.approval.application.outbox.OutboxWorker;
import com.bs.approval.domain.outbox.EventTransport;
import com.bs.approval.domain.outbox.OutboxStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OutboxWorkerTest {
    private final OutboxStore store = mock(OutboxStore.class);
    private final OutboxStore.Delivery event = new OutboxStore.Delivery("event", "app", "TYPE", "{}", Instant.now(), "token", 1);
    private final ConcurrentLinkedQueue<String> outcomes = new ConcurrentLinkedQueue<>();
    private final CountDownLatch processed = new CountDownLatch(1);
    private final OutboxWorker.Observer observer = new OutboxWorker.Observer() {
        public void outcome(String outcome) { outcomes.add(outcome); }
        public void duration(long nanos) { processed.countDown(); }
    };

    @Test
    void backpressureDoesNotClaimQueuedEventsAndShutdownInterruptsNetwork() throws Exception {
        when(store.claim(30, 3)).thenReturn(Optional.of(event));
        var entered = new CountDownLatch(1);
        EventTransport transport = delivery -> { entered.countDown(); new CountDownLatch(1).await(); };
        var worker = new OutboxWorker(store, transport, observer, 1, 1, 30, 3, Duration.ZERO);
        try {
            worker.poll();
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) worker.poll();
            assertEquals(1, worker.queuedTasks());
            verify(store, times(1)).claim(30, 3); // 排队项没有租约。
            assertTrue(outcomes.contains("backpressure"));
        } finally { worker.close(); }
        assertTrue(worker.isTerminated());
        assertTrue(outcomes.contains("interrupted"));
        worker.poll();
        verify(store, never()).acknowledge(any());
        verify(store, never()).fail(any(), anyBoolean(), anyInt(), anyString());
    }

    @Test
    void acknowledgementFailureLeavesLeaseForRecoveryInsteadOfSendingAgain() throws Exception {
        when(store.claim(30, 3)).thenReturn(Optional.of(event), Optional.empty());
        when(store.acknowledge(event)).thenThrow(new IllegalStateException("db unavailable"));
        EventTransport transport = mock(EventTransport.class);
        try (var worker = new OutboxWorker(store, transport, observer, 1, 1, 30, 3, Duration.ofSeconds(2))) {
            worker.poll();
            assertTrue(processed.await(3, TimeUnit.SECONDS));
        }
        verify(transport, times(1)).send(event);
        verify(store, never()).fail(any(), anyBoolean(), anyInt(), anyString());
        assertTrue(outcomes.contains("infrastructure_error"));
    }

    @Test
    void transientFailureSchedulesRetryWithoutSleepingInWorker() throws Exception {
        when(store.claim(30, 3)).thenReturn(Optional.of(event), Optional.empty());
        when(store.fail(eq(event), eq(false), anyInt(), eq("HTTP_503"))).thenReturn(true);
        try (var worker = new OutboxWorker(store, delivery -> {
            throw new EventTransport.DeliveryFailure("HTTP_503", true);
        }, observer, 1, 1, 30, 3, Duration.ofSeconds(2))) {
            worker.poll();
            assertTrue(processed.await(3, TimeUnit.SECONDS));
        }
        verify(store).fail(eq(event), eq(false), intThat(delay -> delay >= 2 && delay <= 5), eq("HTTP_503"));
        assertTrue(outcomes.contains("retry"));
    }

    @Test
    void lastAttemptBecomesDeadAndStaleCompletionIsVisible() throws Exception {
        var last = new OutboxStore.Delivery("event", "app", "TYPE", "{}", Instant.now(), "token", 3);
        when(store.claim(30, 3)).thenReturn(Optional.of(last), Optional.empty());
        when(store.fail(eq(last), eq(true), anyInt(), eq("NETWORK_ERROR"))).thenReturn(false);
        try (var worker = new OutboxWorker(store, delivery -> {
            throw new EventTransport.DeliveryFailure("NETWORK_ERROR", true);
        }, observer, 1, 1, 30, 3, Duration.ofSeconds(2))) {
            worker.poll();
            assertTrue(processed.await(3, TimeUnit.SECONDS));
        }
        verify(store).fail(eq(last), eq(true), anyInt(), eq("NETWORK_ERROR"));
        assertTrue(outcomes.contains("stale"));
    }

    @Test
    void retriesHaveBoundedJitterAndInvalidCapacityFailsFast() {
        for (int i = 0; i < 100; i++) {
            assertTrue(OutboxWorker.retryDelaySeconds(1) >= 2);
            int delay = OutboxWorker.retryDelaySeconds(20);
            assertTrue(delay >= 150 && delay <= 300);
        }
        assertThrows(IllegalArgumentException.class, () -> new OutboxWorker(store, d -> {}, observer,
                0, 1, 30, 3, Duration.ZERO));
    }
}
