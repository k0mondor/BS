package com.bs.approval;

import com.bs.approval.domain.identity.LoginLimiter;
import com.bs.approval.infrastructure.identity.RedisLoginLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class LoginLimiterTest {
    @Test void blockedRequestNeverStartsAuthenticationAndReportsRetryAfter() {
        var auth = mock(com.bs.approval.application.identity.AuthService.class);
        var limiter = mock(LoginLimiter.class);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "198.51.100.1");
        doThrow(new LoginLimiter.Limited(12)).when(limiter).check("alice", "127.0.0.1");
        var controller = new com.bs.approval.presentation.identity.AuthController(auth, limiter, false);
        var failure = assertThrows(LoginLimiter.Limited.class, () -> controller.login(
                new com.bs.approval.presentation.identity.AuthController.LoginRequest("alice", "password"), request));
        verifyNoInteractions(auth);
        var response = new com.bs.approval.presentation.identity.ApiErrors().loginLimited(failure);
        assertEquals(429, response.getStatusCode().value());
        assertEquals("12", response.getHeaders().getFirst("Retry-After"));
        try (var validation = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            // MySQL 不区分重音的排序规则不能成为绕过同一账号额度的入口。
            assertFalse(validation.getValidator().validate(
                    new com.bs.approval.presentation.identity.AuthController.LoginRequest("ál ice", "password")).isEmpty());
        }
    }
    @Test void disabledProtectionDoesNotCallRedis() {
        var redis = mock(StringRedisTemplate.class);
        new RedisLoginLimiter(redis, false, 10, 50, 60).check("alice", "127.0.0.1");
        verifyNoInteractions(redis);
    }
    @Test void redisFailureFailsClosed() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("unavailable"));
        assertThrows(LoginLimiter.Unavailable.class,
                () -> new RedisLoginLimiter(redis, true, 10, 50, 60).check("alice", "127.0.0.1"));
    }
}
