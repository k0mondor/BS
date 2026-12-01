package com.bs.approval.config;

import com.bs.approval.application.outbox.OutboxWorker;
import com.bs.approval.domain.outbox.OutboxStore;
import com.bs.approval.infrastructure.outbox.HttpEventTransport;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@Profile("mysql")
@EnableScheduling
@ConditionalOnProperty(name = "approval.outbox.enabled", havingValue = "true")
public class OutboxConfig {
    @Bean
    HttpEventTransport outboxTransport(ObjectMapper json,
            @Value("${approval.outbox.endpoint}") URI endpoint,
            @Value("${approval.outbox.token}") String token,
            @Value("${approval.outbox.request-timeout-seconds:5}") int timeout,
            @Value("${approval.outbox.allow-local-http:false}") boolean localHttp) {
        return new HttpEventTransport(json, endpoint, token, Duration.ofSeconds(timeout), localHttp);
    }

    @Bean
    OutboxWorker outboxWorker(OutboxStore store, HttpEventTransport transport, MeterRegistry meters,
            @Value("${approval.outbox.threads:2}") int threads,
            @Value("${approval.outbox.queue-capacity:4}") int queue,
            @Value("${approval.outbox.lease-seconds:30}") int lease,
            @Value("${approval.outbox.request-timeout-seconds:5}") int timeout,
            @Value("${approval.outbox.max-attempts:8}") int attempts,
            @Value("${approval.outbox.shutdown-wait-seconds:15}") int shutdownWait) {
        if (lease < timeout + 10) throw new IllegalArgumentException("Outbox lease needs timeout + 10 seconds margin");
        var observer = new OutboxWorker.Observer() {
            @Override public void outcome(String outcome) {
                meters.counter("approval.outbox.attempts", "outcome", outcome).increment();
            }
            @Override public void duration(long nanos) {
                meters.timer("approval.outbox.processing").record(nanos, TimeUnit.NANOSECONDS);
            }
        };
        var worker = new OutboxWorker(store, transport, observer, threads, queue, lease, attempts, Duration.ofSeconds(shutdownWait));
        Gauge.builder("approval.outbox.threads.active", worker, OutboxWorker::activeThreads).register(meters);
        Gauge.builder("approval.outbox.queue.size", worker, OutboxWorker::queuedTasks).register(meters);
        return worker;
    }

    @Bean
    OutboxSchedule outboxSchedule(OutboxWorker worker, OutboxStore store, MeterRegistry meters) {
        return new OutboxSchedule(worker, store, meters);
    }

    static class OutboxSchedule {
        private final OutboxWorker worker;
        private final OutboxStore store;
        private final MeterRegistry meters;
        private volatile OutboxStore.Backlog snapshot = new OutboxStore.Backlog(0, 0, 0, 0);
        OutboxSchedule(OutboxWorker worker, OutboxStore store, MeterRegistry meters) {
            this.worker = worker;
            this.store = store;
            this.meters = meters;
            Gauge.builder("approval.outbox.pending", this, s -> s.snapshot.pending()).register(meters);
            Gauge.builder("approval.outbox.processing.count", this, s -> s.snapshot.processing()).register(meters);
            Gauge.builder("approval.outbox.dead", this, s -> s.snapshot.dead()).register(meters);
            Gauge.builder("approval.outbox.oldest.seconds", this, s -> s.snapshot.oldestPendingSeconds()).register(meters);
        }
        @Scheduled(initialDelayString = "${approval.outbox.poll-delay-ms:1000}",
                fixedDelayString = "${approval.outbox.poll-delay-ms:1000}")
        public void poll() { worker.poll(); }

        // 指标采集不在每次 scrape 查询数据库，数据库异常时保留最后样本并计错。
        @Scheduled(initialDelayString = "${approval.outbox.metrics-delay-ms:30000}",
                fixedDelayString = "${approval.outbox.metrics-delay-ms:30000}")
        public void sample() {
            try { snapshot = store.backlog(); }
            catch (RuntimeException failure) { meters.counter("approval.outbox.metrics.errors").increment(); }
        }
    }
}
