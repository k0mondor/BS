package com.bs.approval.config;

import com.bs.approval.application.travel.AttachmentCleanup;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@Profile("mysql")
@EnableScheduling
@ConditionalOnProperty(name = "approval.files.cleanup-enabled", havingValue = "true", matchIfMissing = true)
public class AttachmentCleanupConfig {
    private final AttachmentCleanup cleanup;

    public AttachmentCleanupConfig(AttachmentCleanup cleanup) { this.cleanup = cleanup; }

    @Scheduled(initialDelayString = "${approval.files.cleanup-delay-ms:3600000}",
            fixedDelayString = "${approval.files.cleanup-delay-ms:3600000}")
    public void clean() { cleanup.clean(); }
}
