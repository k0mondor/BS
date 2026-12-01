package com.bs.approval.infrastructure.outbox;

import com.bs.approval.domain.outbox.EventTransport;
import com.bs.approval.domain.outbox.OutboxStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** 固定、由运维配置的通知接收端。不是接受用户 URL 的通用 webhook 代理。 */
public final class HttpEventTransport implements EventTransport, AutoCloseable {
    private final HttpClient client;
    private final ObjectMapper json;
    private final URI endpoint;
    private final String token;
    private final Duration timeout;

    public HttpEventTransport(ObjectMapper json, URI endpoint, String token, Duration timeout, boolean allowLocalHttp) {
        boolean local = "http".equals(endpoint.getScheme()) && allowLocalHttp
                && ("localhost".equals(endpoint.getHost()) || "127.0.0.1".equals(endpoint.getHost()));
        if ((!"https".equals(endpoint.getScheme()) && !local) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getFragment() != null || endpoint.getQuery() != null
                || token == null || token.isBlank() || token.length() > 4096
                || token.chars().anyMatch(c -> c < 33 || c > 126)
                || timeout.compareTo(Duration.ofSeconds(1)) < 0 || timeout.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Invalid outbox endpoint, token or timeout");
        }
        this.json = json;
        this.endpoint = endpoint;
        this.token = token;
        this.timeout = timeout;
        client = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public void send(OutboxStore.Delivery delivery) throws DeliveryFailure, InterruptedException {
        if (delivery.payload().length() > 65536) throw new DeliveryFailure("PAYLOAD_TOO_LARGE", false);
        byte[] body;
        try {
            var payload = json.readTree(delivery.payload());
            if (payload == null || !payload.isObject() || !payload.path("schemaVersion").isIntegralNumber()
                    || !payload.path("schemaVersion").canConvertToInt() || payload.path("schemaVersion").intValue() != 1) {
                throw new DeliveryFailure("UNSUPPORTED_PAYLOAD", false);
            }
            var envelope = json.createObjectNode();
            envelope.put("schemaVersion", 1);
            envelope.put("eventId", delivery.id());
            envelope.put("applicationId", delivery.applicationId());
            envelope.put("eventType", delivery.type());
            envelope.put("occurredAt", delivery.createdAt().toString());
            envelope.set("data", payload);
            body = json.writeValueAsBytes(envelope);
            if (body.length > 65536) throw new DeliveryFailure("PAYLOAD_TOO_LARGE", false);
        } catch (JsonProcessingException invalid) {
            throw new DeliveryFailure("INVALID_JSON", false);
        }
        var request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", delivery.id())
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        try {
            // 只需要状态码；关闭响应流，不读取无限/敏感的响应体。
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var ignored = response.body()) {
                int status = response.statusCode();
                if (status >= 200 && status < 300) return;
                throw new DeliveryFailure("HTTP_" + status, status == 408 || status == 429 || status >= 500);
            }
        } catch (IOException failure) {
            throw new DeliveryFailure("NETWORK_ERROR", true);
        }
    }

    @Override public void close() { client.shutdownNow(); }
}
