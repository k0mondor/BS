package com.bs.approval;

import com.bs.approval.domain.identity.LoginLimiter;
import com.bs.approval.infrastructure.identity.RedisLoginLimiter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
class LoginLimiterIT {
    @Container static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
    LettuceConnectionFactory factory;
    StringRedisTemplate redis;
    @BeforeEach void setup() {
        factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        factory.afterPropertiesSet(); factory.start();
        redis = new StringRedisTemplate(factory);
        try (var connection = factory.getConnection()) { connection.serverCommands().flushDb(); }
    }
    @AfterEach void close() { factory.destroy(); }
    @Test void concurrentRequestsShareAtomicBudget() throws Exception {
        var limiter = new RedisLoginLimiter(redis, true, 10, 50, 60);
        try (var pool = Executors.newFixedThreadPool(20)) {
            var futures = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i=0;i<40;i++) futures.add(pool.submit(() -> {
                try { limiter.check("Alice", "127.0.0.1"); return true; }
                catch (LoginLimiter.Limited expected) { return false; }
            }));
            int accepted=0;
            for (var future : futures) if (future.get(10, TimeUnit.SECONDS)) accepted++;
            assertEquals(10, accepted);
        }
    }
    @Test void normalizedAccountCannotBypassAndKeysExpire() throws Exception {
        var limiter = new RedisLoginLimiter(redis, true, 1, 50, 1);
        limiter.check(" Alice ", "127.0.0.1");
        assertThrows(LoginLimiter.Limited.class, () -> limiter.check("alice", "127.0.0.2"));
        for (String key : redis.keys("approval:*")) assertTrue(redis.getExpire(key, TimeUnit.MILLISECONDS) > 0);
        Thread.sleep(1100);
        assertDoesNotThrow(() -> limiter.check("alice", "127.0.0.1"));
    }
    @Test void addressBudgetCannotBeBypassedWithDifferentAccounts() {
        var limiter = new RedisLoginLimiter(redis, true, 10, 1, 60);
        limiter.check("alice", "127.0.0.1");
        assertThrows(LoginLimiter.Limited.class, () -> limiter.check("bob", "127.0.0.1"));
        // 被地址拒绝的请求不消耗 bob 的账户额度。
        assertDoesNotThrow(() -> limiter.check("bob", "127.0.0.2"));
    }
}
