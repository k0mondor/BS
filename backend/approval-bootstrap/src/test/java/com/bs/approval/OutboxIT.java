package com.bs.approval;

import com.bs.approval.application.outbox.OutboxWorker;
import com.bs.approval.domain.outbox.OutboxStore;
import com.bs.approval.infrastructure.identity.LocalDemoDataInitializer;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {"approval.reminders.enabled=false","approval.demo.enabled=false", "approval.files.cleanup-enabled=false",
        "approval.auth.secret=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXowMTIzNDU2Nzg=",
        "approval.outbox.enabled=true", "approval.outbox.endpoint=http://127.0.0.1:1/events",
        "approval.outbox.token=test-only", "approval.outbox.allow-local-http=true",
        "approval.outbox.poll-delay-ms=86400000", "approval.outbox.metrics-delay-ms=86400000"})
@ActiveProfiles({"mysql", "local"})
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OutboxIT {
    private static final Path ROOT = Path.of(System.getProperty("java.io.tmpdir"), "bs-outbox-it-" + UUID.randomUUID()).toAbsolutePath();
    @Container static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse(
            System.getProperty("test.mysql.image", "mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("outbox_test").withUsername("outbox_test").withPassword("test-only-password");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("approval.files.root", ROOT::toString);
    }
    @Autowired OutboxStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired LocalDemoDataInitializer initializer;
    @Autowired PlatformTransactionManager transactions;
    @Autowired OutboxWorker configuredWorker;
    @Autowired MeterRegistry meters;
    private String application;

    @BeforeEach void seedOnlyIsolatedDatabase() {
        jdbc.update("DELETE FROM business_outbox");
        jdbc.update("DELETE FROM approval_application");
        initializer.initialize("Demo-test-password-123");
        long owner = jdbc.queryForObject("SELECT id FROM user_account WHERE username='demo.employee'", Long.class);
        long department = jdbc.queryForObject("SELECT department_id FROM user_account WHERE id=?", Long.class, owner);
        application = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO approval_application(id,application_number,application_type,owner_id,department_id,
                status,created_at,updated_at) VALUES (?,?,'TRAVEL',?,?,'IN_REVIEW',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """, application, "TR-" + application, owner, department);
    }
    @AfterAll static void removeEmptyTestDirectory() throws Exception {
        assertTrue(ROOT.normalize().startsWith(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize()));
        assertTrue(ROOT.getFileName().toString().startsWith("bs-outbox-it-"));
        Files.deleteIfExists(ROOT);
    }
    private String event() {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO business_outbox(id,application_id,event_type,event_key,payload_json)
                VALUES (?,?,'TRAVEL_SUBMITTED',?,'{"schemaVersion":1}')
                """, id, application, id);
        return id;
    }
    private void expire(String id) {
        jdbc.update("UPDATE business_outbox SET lease_until=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND,available_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?", id);
    }
    private String status(String id) { return jdbc.queryForObject("SELECT status FROM business_outbox WHERE id=?", String.class, id); }

    @Test void competingConnectionsClaimDistinctEvents() throws Exception {
        for (int i = 0; i < 20; i++) event();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(20)) {
            var futures = new ArrayList<java.util.concurrent.Future<OutboxStore.Delivery>>();
            for (int i = 0; i < 20; i++) futures.add(pool.submit(() -> { start.await(); return store.claim(30, 3).orElseThrow(); }));
            start.countDown();
            var ids = new HashSet<String>();
            var tokens = new HashSet<String>();
            for (var future : futures) {
                var delivery = future.get(15, TimeUnit.SECONDS);
                assertTrue(ids.add(delivery.id())); assertTrue(tokens.add(delivery.token()));
                assertEquals(1, delivery.attempt());
            }
            assertEquals(20, ids.size());
        }
        assertTrue(store.claim(30, 3).isEmpty());
        assertEquals(20, store.backlog().processing());
    }

    @Test void lockedRowIsSkippedInsteadOfBlockingOtherConsumer() throws Exception {
        String locked = event(); String free = event();
        try (var pool = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                jdbc.queryForList("SELECT id FROM business_outbox WHERE id=? FOR UPDATE", locked);
                try { assertEquals(free, pool.submit(() -> store.claim(30, 3).orElseThrow().id()).get(3, TimeUnit.SECONDS)); }
                catch (Exception failure) { throw new AssertionError(failure); }
            });
        }
    }

    @Test void expiredLeaseCannotAcknowledgeEvenBeforeAnotherConsumerClaims() {
        String id = event(); var old = store.claim(30, 3).orElseThrow();
        expire(id);
        assertFalse(store.acknowledge(old));
        assertFalse(store.fail(old, true, 0, "HTTP_400"));
        var replacement = store.claim(30, 3).orElseThrow();
        assertEquals(id, replacement.id()); assertEquals(2, replacement.attempt());
        assertNotEquals(old.token(), replacement.token());
        assertFalse(store.acknowledge(old));
        assertFalse(store.fail(old, false, 5, "HTTP_503"));
        assertTrue(store.acknowledge(replacement));
        assertEquals("DELIVERED", status(id));
        assertFalse(store.acknowledge(replacement));
    }

    @Test void failedSendWaitsUntilDueAndCrashBudgetEventuallyStopsPoisonEvent() {
        String id = event(); var first = store.claim(30, 2).orElseThrow();
        assertTrue(store.fail(first, false, 60, "HTTP_503"));
        assertTrue(store.claim(30, 2).isEmpty());
        jdbc.update("UPDATE business_outbox SET available_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?", id);
        var second = store.claim(30, 2).orElseThrow();
        assertEquals(2, second.attempt());
        expire(id); // 模拟进程在最后一次领取后退出，没有机会写失败状态。
        assertTrue(store.claim(30, 2).isEmpty());
        assertEquals("DEAD", status(id));
        assertEquals("ATTEMPTS_EXHAUSTED", jdbc.queryForObject("SELECT last_error FROM business_outbox WHERE id=?", String.class, id));
        assertEquals(1, store.backlog().dead());
    }

    @Test void permanentFailureIsTerminalAndStateConstraintRejectsBrokenLease() {
        String id = event(); var claimed = store.claim(30, 3).orElseThrow();
        assertTrue(store.fail(claimed, true, 0, "HTTP_401"));
        assertEquals("DEAD", status(id));
        assertTrue(store.claim(30, 3).isEmpty());
        var failure = assertThrows(org.springframework.dao.DataAccessException.class,
                () -> jdbc.update("UPDATE business_outbox SET status='PROCESSING' WHERE id=?", id));
        assertEquals(3819, ((java.sql.SQLException) failure.getMostSpecificCause()).getErrorCode());
    }

    @Test void uncommittedOrRolledBackBusinessEventsAreNeverClaimed() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            event();
            // claim 使用独立连接/事务；SKIP LOCKED 跳过尚未提交的事件。
            assertTrue(store.claim(30, 3).isEmpty());
            tx.setRollbackOnly();
        });
        assertTrue(store.claim(30, 3).isEmpty());
        assertEquals(0L, store.backlog().pending());
    }

    @Test void networkDeliveryRunsAfterClaimCommitAndCompletionPersists() throws Exception {
        String id = event();
        var done = new CountDownLatch(1);
        var outcome = new java.util.concurrent.atomic.AtomicReference<String>();
        var observer = new OutboxWorker.Observer() {
            public void outcome(String value) { if ("delivered".equals(value)) outcome.set(value); }
            public void duration(long nanos) { done.countDown(); }
        };
        try (var worker = new OutboxWorker(store, delivery -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals("PROCESSING", status(delivery.id()));
            assertEquals(delivery.token(), jdbc.queryForObject("SELECT lease_token FROM business_outbox WHERE id=?", String.class, delivery.id()));
        }, observer, 1, 1, 30, 3, Duration.ofSeconds(2))) {
            worker.poll();
            assertTrue(done.await(5, TimeUnit.SECONDS));
        }
        assertEquals("delivered", outcome.get());
        assertEquals("DELIVERED", status(id));
        assertNotNull(jdbc.queryForObject("SELECT delivered_at FROM business_outbox WHERE id=?", java.sql.Timestamp.class, id));
        assertNotNull(meters.find("approval.outbox.queue.size").gauge());
    }

    @Test void remoteSuccessWithLostLocalAckReplaysSameIdAndOnlyOneReceiverEffect() throws Exception {
        // 接收方测试替身把效果持久化；仅在 Testcontainers 的 outbox_test 中创建该表。
        jdbc.execute("CREATE TABLE test_receiver_inbox(event_id CHAR(36) PRIMARY KEY, payload LONGTEXT NOT NULL)");
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var executor = Executors.newSingleThreadExecutor();
        server.setExecutor(executor);
        server.createContext("/events", exchange -> {
            String payload = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            String eventId = json.readTree(payload).path("eventId").asText();
            // 实际服务须在同一事务中保存 Inbox 和业务效果；本替身的效果就是保存通知正文。
            new TransactionTemplate(transactions).executeWithoutResult(tx -> jdbc.update("""
                    INSERT INTO test_receiver_inbox(event_id,payload) VALUES (?,?)
                    ON DUPLICATE KEY UPDATE event_id=event_id
                    """, eventId, payload));
            exchange.sendResponseHeaders(204, -1); exchange.close();
        });
        server.start();
        try (var transport = new com.bs.approval.infrastructure.outbox.HttpEventTransport(json,
                java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/events"),
                "test-only", Duration.ofSeconds(2), true)) {
            String id = event(); var first = store.claim(30, 3).orElseThrow();
            transport.send(first);
            // 接收方已提交，但本地进程在 acknowledge 前退出。
            expire(id);
            var next = store.claim(30, 3).orElseThrow();
            transport.send(next);
            assertTrue(store.acknowledge(next));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM test_receiver_inbox", Integer.class));
            assertEquals("DELIVERED", status(id));
        } finally {
            server.stop(0); executor.shutdownNow();
            jdbc.execute("DROP TABLE test_receiver_inbox");
        }
    }
}
