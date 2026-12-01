package com.bs.approval;

import com.bs.approval.domain.outbox.EventTransport.DeliveryFailure;
import com.bs.approval.domain.outbox.OutboxStore;
import com.bs.approval.infrastructure.outbox.HttpEventTransport;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class HttpEventTransportTest {
    private final ObjectMapper json = new ObjectMapper();
    private HttpServer server;
    private java.util.concurrent.ExecutorService executor;
    private URI endpoint;
    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newFixedThreadPool(2);
        server.setExecutor(executor);
        server.start();
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/events");
    }
    @AfterEach void stop() { server.stop(0); executor.shutdownNow(); }
    private OutboxStore.Delivery event(String payload) {
        return new OutboxStore.Delivery(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                "TRAVEL_SUBMITTED", payload, Instant.parse("2026-12-01T00:00:00Z"), UUID.randomUUID().toString(), 1);
    }
    private HttpEventTransport transport() {
        return new HttpEventTransport(json, endpoint, "test-only-token", Duration.ofSeconds(1), true);
    }

    @Test void stableKeyAndPayloadAllowReceiverDeduplicationAfterLostAcknowledgement() throws Exception {
        var effects = new ConcurrentHashMap<String, String>();
        var requests = new AtomicInteger();
        var violation = new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/events", exchange -> {
            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            if (!"Bearer test-only-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) violation.set("auth");
            if (!key.equals(json.readTree(body).path("eventId").asText())) violation.set("id");
            String previous = effects.putIfAbsent(key, body);
            if (previous != null && !previous.equals(body)) violation.set("body");
            // 第一次已经产生效果，但模拟响应丢失；第二次返回已有结果。
            exchange.sendResponseHeaders(requests.incrementAndGet() == 1 ? 503 : 204, -1);
            exchange.close();
        });
        try (var transport = transport()) {
            var event = event("{\"schemaVersion\":1,\"recipientId\":\"1\"}");
            assertTrue(assertThrows(DeliveryFailure.class, () -> transport.send(event)).retryable());
            transport.send(event);
        }
        assertEquals(2, requests.get());
        assertEquals(1, effects.size());
        assertNull(violation.get());
    }

    @ParameterizedTest
    @CsvSource({"400,false", "401,false", "409,false", "429,true", "408,true", "500,true", "503,true", "302,false"})
    void classifiesFailuresAndNeverFollowsRedirect(int status, boolean retryable) {
        var redirected = new AtomicInteger();
        server.createContext("/events", exchange -> {
            exchange.getResponseHeaders().add("Location", "/other");
            exchange.sendResponseHeaders(status, -1); exchange.close();
        });
        server.createContext("/other", exchange -> { redirected.incrementAndGet(); exchange.sendResponseHeaders(204, -1); exchange.close(); });
        try (var transport = transport()) {
            var failure = assertThrows(DeliveryFailure.class, () -> transport.send(event("{\"schemaVersion\":1}")));
            assertEquals(retryable, failure.retryable());
            assertEquals("HTTP_" + status, failure.getMessage());
        }
        assertEquals(0, redirected.get());
    }

    @Test void timesOutSlowReceiverAndRejectsMalformedPayloadBeforeSending() {
        var requests = new AtomicInteger();
        server.createContext("/events", exchange -> {
            requests.incrementAndGet();
            try { Thread.sleep(3000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        try (var transport = transport()) {
            assertFalse(assertThrows(DeliveryFailure.class, () -> transport.send(event("{}"))).retryable());
            assertFalse(assertThrows(DeliveryFailure.class, () -> transport.send(event("{\"schemaVersion\":1.5}"))).retryable());
            assertFalse(assertThrows(DeliveryFailure.class, () -> transport.send(event("not json"))).retryable());
            long start = System.nanoTime();
            assertTrue(assertThrows(DeliveryFailure.class, () -> transport.send(event("{\"schemaVersion\":1}"))).retryable());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(3)) < 0);
        }
        assertEquals(1, requests.get());
    }

    @Test void requiresSecureExplicitConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new HttpEventTransport(json, endpoint, "token", Duration.ofSeconds(1), false));
        assertThrows(IllegalArgumentException.class, () -> new HttpEventTransport(json, URI.create("https://user:pass@example.org/events"), "token", Duration.ofSeconds(1), false));
        assertThrows(IllegalArgumentException.class, () -> new HttpEventTransport(json, URI.create("https://example.org/events"), "\r\n", Duration.ofSeconds(1), false));
    }
}
