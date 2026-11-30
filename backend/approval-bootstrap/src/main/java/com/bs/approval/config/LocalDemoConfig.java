package com.bs.approval.config;

import com.bs.approval.infrastructure.identity.LocalDemoDataInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("mysql & local & !prod & !production")
@ConditionalOnProperty(name = "approval.demo.enabled", havingValue = "true")
public class LocalDemoConfig {
    private static final Logger log = LoggerFactory.getLogger(LocalDemoConfig.class);

    @Bean
    CommandLineRunner initializeLocalDemo(LocalDemoDataInitializer initializer,
            @Value("${approval.demo.password:}") String password) {
        return args -> log.info("Local demo initialization: {}", initializer.initialize(password));
    }
}
