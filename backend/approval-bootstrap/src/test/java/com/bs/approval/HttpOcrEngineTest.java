package com.bs.approval;

import com.bs.approval.domain.ocr.OcrEngine;
import com.bs.approval.infrastructure.ocr.HttpOcrEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class HttpOcrEngineTest {
    HttpServer server;
    ExecutorService executor;
    URI endpoint;
    ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    static final String TOKEN="test-only-ocr-token-123456789";
    @BeforeEach void start() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); executor=Executors.newFixedThreadPool(2);
        server.setExecutor(executor); server.start(); endpoint=URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/recognize");
    }
    @AfterEach void close() { server.stop(0); executor.shutdownNow(); }
    HttpOcrEngine engine() { return new HttpOcrEngine(json,endpoint,TOKEN,Duration.ofSeconds(1),true); }
    void respond(int status,String body) {
        server.createContext("/recognize",exchange->{
            exchange.getRequestBody().readAllBytes();
            byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status,bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        });
    }
    @Test void authenticatedProtocolRetainsMachineSuggestions() {
        var violation=new AtomicReference<String>();
        server.createContext("/recognize",exchange->{
            if(!("Bearer "+TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) violation.set("token");
            var payload=json.readTree(exchange.getRequestBody());
            if(!"image/png".equals(payload.path("contentType").asText()) || !"AQID".equals(payload.path("contentBase64").asText())) violation.set("content");
            byte[] bytes="{\"provider\":\"tesseract\",\"rawText\":\"合计 1.23\",\"truncated\":false,\"receiptNumber\":null,\"occurredOn\":\"2026-12-01\",\"amountCents\":123}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        });
        try(var engine=engine()) { var result=engine.recognize("image/png",new byte[]{1,2,3}); assertEquals(123,result.amountCents()); assertEquals("合计 1.23",result.rawText()); }
        assertNull(violation.get());
    }
    @ParameterizedTest @CsvSource({"401,true","422,true","302,true","429,false","503,false"})
    void distinguishesPermanentAndRetryableErrors(int status,boolean terminal) {
        respond(status,"{}");
        try(var engine=engine()) { assertEquals(terminal,assertThrows(OcrEngine.Failure.class,()->engine.recognize("image/png",new byte[]{1})).terminal()); }
    }
    @Test void rejectsOversizedResponseBeforeParsing() {
        respond(200,"x".repeat(70000));
        try(var engine=engine()) { assertThrows(OcrEngine.Failure.class,()->engine.recognize("image/png",new byte[]{1})); }
    }
    @Test void responseBodyCannotHoldWorkerBeyondTimeout() {
        server.createContext("/recognize",exchange->{
            exchange.getRequestBody().readAllBytes(); exchange.sendResponseHeaders(200,10);
            try { Thread.sleep(5000); } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        long start=System.nanoTime();
        try(var engine=engine()) { assertFalse(assertThrows(OcrEngine.Failure.class,()->engine.recognize("image/png",new byte[]{1})).terminal()); }
        assertTrue(Duration.ofNanos(System.nanoTime()-start).toSeconds()<3);
    }
    @Test void validatesConfigurationAndResultFields() {
        assertThrows(IllegalArgumentException.class,()->new HttpOcrEngine(json,URI.create("http://example.com/recognize"),TOKEN,Duration.ofSeconds(1),true));
        assertThrows(IllegalArgumentException.class,()->new HttpOcrEngine(json,endpoint,"short",Duration.ofSeconds(1),true));
        respond(200,"{\"provider\":\"tesseract\",\"rawText\":\"bad\",\"amountCents\":-1}");
        try(var engine=engine()) { assertTrue(assertThrows(OcrEngine.Failure.class,()->engine.recognize("image/png",new byte[]{1})).terminal()); }
    }
}
