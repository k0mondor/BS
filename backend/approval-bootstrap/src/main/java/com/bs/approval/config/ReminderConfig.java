package com.bs.approval.config;

import com.bs.approval.application.travel.ReminderService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@Profile("mysql")
@EnableScheduling
@ConditionalOnProperty(name="approval.reminders.enabled",havingValue="true",matchIfMissing=true)
public class ReminderConfig {
    private final ReminderService service;
    public ReminderConfig(ReminderService service) { this.service=service; }
    @Scheduled(initialDelayString="${approval.reminders.scan-ms:60000}",fixedDelayString="${approval.reminders.scan-ms:60000}")
    public void scan() { service.scan(); }
}
