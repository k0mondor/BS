package com.bs.approval;

import com.bs.approval.config.LocalDemoConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.*;

class LocalDemoConfigTest {
    @Test
    void explicitLocalOptInPassesConfiguredPasswordToInitializer() {
        var initializer = org.mockito.Mockito.mock(
                com.bs.approval.infrastructure.identity.LocalDemoDataInitializer.class);
        org.mockito.Mockito.when(initializer.initialize("Local-test-password-123"))
                .thenReturn(com.bs.approval.infrastructure.identity.LocalDemoDataInitializer.Result.CREATED);
        new ApplicationContextRunner()
                .withInitializer(context -> {
                    context.getEnvironment().setActiveProfiles("mysql", "local");
                    context.getBeanFactory().registerSingleton("localDemoDataInitializer", initializer);
                })
                .withUserConfiguration(LocalDemoConfig.class)
                .withPropertyValues("approval.demo.enabled=true", "approval.demo.password=Local-test-password-123")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    context.getBean("initializeLocalDemo", org.springframework.boot.CommandLineRunner.class).run();
                    org.mockito.Mockito.verify(initializer).initialize("Local-test-password-123");
                });
    }

    @Test
    void demoRunnerRequiresLocalMysqlAndExplicitOptInAndIsExcludedInProduction() {
        assertNoRunner(new String[]{"mysql", "local"}, false);
        assertNoRunner(new String[]{"mysql"}, true);
        assertNoRunner(new String[]{"local"}, true);
        assertNoRunner(new String[]{"mysql", "local", "prod"}, true);
        assertNoRunner(new String[]{"mysql", "local", "production"}, true);
    }

    private void assertNoRunner(String[] profiles, boolean enabled) {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles(profiles))
                .withUserConfiguration(LocalDemoConfig.class)
                .withPropertyValues("approval.demo.enabled=" + enabled)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertFalse(context.containsBean("initializeLocalDemo"));
                });
    }
}
