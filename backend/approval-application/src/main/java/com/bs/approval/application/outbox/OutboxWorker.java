package com.bs.approval.application.outbox;

import com.bs.approval.domain.outbox.EventTransport;
import com.bs.approval.domain.outbox.EventTransport.DeliveryFailure;
import com.bs.approval.domain.outbox.OutboxStore;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** 调度线程只安排工作；工作线程真正运行后才领取事件，网络 IO 不占数据库事务。 */
public final class OutboxWorker implements AutoCloseable {
    public interface Observer {
        void outcome(String outcome);
        void duration(long nanos);
    }
    private static final System.Logger LOG = System.getLogger(OutboxWorker.class.getName());
    private final OutboxStore store;
    private final EventTransport transport;
    private final Observer observer;
    private final ThreadPoolExecutor executor;
    private final Semaphore capacity;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final int slots;
    private final int leaseSeconds;
    private final int maxAttempts;
    private final Duration shutdownWait;

    public OutboxWorker(OutboxStore store, EventTransport transport, Observer observer, int threads,
            int queueCapacity, int leaseSeconds, int maxAttempts, Duration shutdownWait) {
        if (threads < 1 || threads > 16 || queueCapacity < 1 || queueCapacity > 100
                || leaseSeconds < 10 || leaseSeconds > 3600 || maxAttempts < 1 || maxAttempts > 20
                || shutdownWait.isNegative() || shutdownWait.compareTo(Duration.ofMinutes(2)) > 0) {
            throw new IllegalArgumentException("Invalid outbox worker bounds");
        }
        this.store = store;
        this.transport = transport;
        this.observer = observer;
        this.slots = threads + queueCapacity;
        this.capacity = new Semaphore(slots);
        this.leaseSeconds = leaseSeconds;
        this.maxAttempts = maxAttempts;
        this.shutdownWait = shutdownWait;
        var sequence = new AtomicInteger();
        executor = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), runnable -> {
                    // 不继承请求线程的身份或 ThreadLocal；后台事件只使用已经持久化的内容。
                    return Thread.ofPlatform().name("outbox-" + sequence.incrementAndGet())
                            .inheritInheritableThreadLocals(false).unstarted(runnable);
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    public void poll() {
        for (int i = 0; i < slots && !closed.get(); i++) {
            if (!capacity.tryAcquire()) { observer.outcome("backpressure"); break; }
            try {
                executor.execute(() -> {
                    try { if (!closed.get()) processOne(); }
                    finally { capacity.release(); }
                });
            } catch (RejectedExecutionException rejected) {
                capacity.release();
                observer.outcome("rejected");
                break; // 没有领取任何事件，绝不使用 CallerRuns 在调度线程发送。
            }
        }
    }

    private void processOne() {
        long started = System.nanoTime();
        boolean claimed = false;
        try {
            var candidate = store.claim(leaseSeconds, maxAttempts);
            if (candidate.isEmpty()) return;
            var delivery = candidate.get();
            claimed = true;
            observer.outcome("claimed");
            try {
                transport.send(delivery);
            } catch (DeliveryFailure failure) {
                boolean terminal = !failure.retryable() || delivery.attempt() >= maxAttempts;
                boolean updated = store.fail(delivery, terminal, retryDelaySeconds(delivery.attempt()), failure.getMessage());
                observer.outcome(updated ? (terminal ? "dead" : "retry") : "stale");
                return;
            } catch (InterruptedException interrupted) {
                // 取消时外部结果可能未知，保留租约，重启后以同一个事件 ID 重试。
                Thread.currentThread().interrupt();
                observer.outcome("interrupted");
                return;
            }
            // 确认失败也不得再发送一次或擅自标记成功；让租约恢复协议收敛。
            observer.outcome(store.acknowledge(delivery) ? "delivered" : "stale");
        } catch (RuntimeException failure) {
            observer.outcome("infrastructure_error");
            // 不打印外部响应、payload、URL 或可能携带密码的异常消息。
            LOG.log(System.Logger.Level.WARNING, "Outbox attempt failed: {0}", failure.getClass().getSimpleName());
        } finally {
            if (claimed) observer.duration(System.nanoTime() - started);
        }
    }

    public static int retryDelaySeconds(int attempt) {
        int ceiling = (int) Math.min(300L, 5L << Math.min(20, Math.max(0, attempt - 1)));
        return ThreadLocalRandom.current().nextInt(Math.max(1, ceiling / 2), ceiling + 1);
    }

    public int activeThreads() { return executor.getActiveCount(); }
    public int queuedTasks() { return executor.getQueue().size(); }
    public boolean isTerminated() { return executor.isTerminated(); }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownWait.toMillis(), TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        if (!executor.isTerminated()) LOG.log(System.Logger.Level.WARNING, "Outbox workers still stopping");
    }
}
