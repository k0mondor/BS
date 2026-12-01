package com.bs.approval.infrastructure.identity;

import com.bs.approval.domain.identity.LoginLimiter;
import com.bs.approval.domain.travel.Digests;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
@Profile("mysql")
public class RedisLoginLimiter implements LoginLimiter {
    // 同一 hash tag 保证双维度 Lua 在 Redis Cluster 中落在同一 slot。
    // 超限时不继续加计数、不延长窗口；两个维度一起放行或一起拒绝。
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>("""
            local wait = 0
            for i=1,2 do
              local count = tonumber(redis.call('GET', KEYS[i]) or '0')
              if count >= tonumber(ARGV[i]) then
                local ttl = redis.call('PTTL', KEYS[i])
                if ttl < 0 then
                  redis.call('PEXPIRE', KEYS[i], ARGV[3])
                  ttl = tonumber(ARGV[3])
                end
                wait = math.max(wait, ttl, 1)
              end
            end
            if wait > 0 then return wait end
            for i=1,2 do
              redis.call('INCR', KEYS[i])
              if redis.call('PTTL', KEYS[i]) < 0 then redis.call('PEXPIRE', KEYS[i], ARGV[3]) end
            end
            return 0
            """, Long.class);
    private final StringRedisTemplate redis;
    private final boolean enabled;
    private final int accountLimit;
    private final int addressLimit;
    private final int windowSeconds;

    public RedisLoginLimiter(StringRedisTemplate redis,
            @Value("${approval.login-limit.enabled:false}") boolean enabled,
            @Value("${approval.login-limit.account-limit:10}") int accountLimit,
            @Value("${approval.login-limit.address-limit:50}") int addressLimit,
            @Value("${approval.login-limit.window-seconds:60}") int windowSeconds) {
        if (accountLimit < 1 || addressLimit < 1 || windowSeconds < 1 || windowSeconds > 3600) {
            throw new IllegalArgumentException("Invalid login limit configuration");
        }
        this.redis = redis; this.enabled = enabled; this.accountLimit = accountLimit;
        this.addressLimit = addressLimit; this.windowSeconds = windowSeconds;
    }

    @Override public void check(String username, String address) {
        if (!enabled) return;
        Long wait;
        try {
            wait = redis.execute(SCRIPT, List.of(key("account", username.strip().toLowerCase(Locale.ROOT)),
                    key("address", address)), Integer.toString(accountLimit), Integer.toString(addressLimit),
                    Long.toString(windowSeconds * 1000L));
        } catch (org.springframework.dao.DataAccessException failure) {
            // 已开启保护时 Redis 故障拒绝本次登录，不静默放开暴力尝试。
            throw new Unavailable();
        }
        if (wait == null) throw new Unavailable();
        if (wait > 0) throw new Limited(Math.max(1, (wait + 999) / 1000));
    }

    private static String key(String dimension, String value) {
        return "approval:{login-limit}:" + dimension + ":" + Digests.sha256(value.getBytes(StandardCharsets.UTF_8));
    }
}
