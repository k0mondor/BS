package com.bs.approval.config;

import com.bs.approval.application.business.ReceiptOcrWorker;
import com.bs.approval.domain.ocr.OcrStore;
import com.bs.approval.domain.travel.PrivateFiles;
import com.bs.approval.infrastructure.ocr.HttpOcrEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.*;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;

@Configuration @Profile("mysql") @EnableScheduling
@ConditionalOnProperty(name="approval.ocr.enabled",havingValue="true")
public class ReceiptOcrConfig {
    @Bean HttpOcrEngine receiptOcrEngine(ObjectMapper json,@Value("${approval.ocr.endpoint}") URI endpoint,
            @Value("${approval.ocr.token}") String token,@Value("${approval.ocr.allow-local-http:false}") boolean local) {
        return new HttpOcrEngine(json,endpoint,token,Duration.ofSeconds(45),local);
    }
    @Bean ReceiptOcrWorker receiptOcrWorker(OcrStore jobs,HttpOcrEngine engine,PrivateFiles files,MeterRegistry meters) {
        var worker=new ReceiptOcrWorker(jobs,engine,files,2,2,90,3);
        Gauge.builder("approval.ocr.threads.active",worker,ReceiptOcrWorker::activeThreads).register(meters);
        Gauge.builder("approval.ocr.queue.size",worker,ReceiptOcrWorker::queuedTasks).register(meters);
        return worker;
    }
    @Bean Schedule receiptOcrSchedule(ReceiptOcrWorker worker) { return new Schedule(worker); }
    static class Schedule {
        private final ReceiptOcrWorker worker;
        Schedule(ReceiptOcrWorker worker) { this.worker=worker; }
        @Scheduled(initialDelayString="${approval.ocr.poll-ms:2000}",fixedDelayString="${approval.ocr.poll-ms:2000}")
        public void poll() { worker.poll(); }
    }
}
