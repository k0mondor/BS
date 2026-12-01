package com.bs.approval.application.identity;
import com.bs.approval.domain.identity.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("mysql")
public class AuthService {
    private final UserAccountRepository users;
    private final PasswordHasher passwords;
    private final SessionStore sessions;
    private final AccessTokens tokens;
    private final String dummyHash;
    private final SecureRandom random = new SecureRandom();

    public AuthService(UserAccountRepository users, PasswordHasher passwords, SessionStore sessions, AccessTokens tokens) {
        this.users = users; this.passwords = passwords; this.sessions = sessions; this.tokens = tokens;
        this.dummyHash = passwords.hash(UUID.randomUUID().toString());
    }

    @Transactional
    public Grant login(String username, String password) {
        var candidate = users.findByUsername(username);
        boolean matched = passwords.matches(password, candidate.map(UserAccount::passwordHash).orElse(dummyHash));
        if (!matched || candidate.isEmpty() || candidate.get().status() == AccountStatus.DISABLED) throw new AuthFailure();
        var user = candidate.get();
        String id = UUID.randomUUID().toString();
        String refresh = secret();
        Instant expires = Instant.now().plus(7, ChronoUnit.DAYS);
        sessions.create(id, user.id(), user.authVersion(), digest(refresh), expires);
        return new Grant(tokens.issue(user, id), refresh, expires);
    }

    @Transactional
    public Grant refresh(String refresh) {
        if (refresh == null || refresh.length() > 128) throw new AuthFailure();
        String hash = digest(refresh);
        var owner = sessions.lockByRefreshHash(hash).orElseThrow(AuthFailure::new);
        String replacement = secret();
        if (!sessions.rotate(owner.id(), hash, digest(replacement))) throw new AuthFailure();
        return new Grant(tokens.issue(owner.user(), owner.id()), replacement, owner.expiresAt());
    }

    @Transactional
    public void logout(String sessionId) { sessions.revoke(sessionId); }

    public UserAccount current(String sessionId, String username) {
        return sessions.current(sessionId, username, false).orElseThrow(AuthFailure::new);
    }

    private String secret() {
        byte[] bytes = new byte[32]; random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    private String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    public record Grant(String accessToken, String refreshToken, Instant refreshExpiresAt) {
        @Override public String toString() { return "Grant[redacted]"; }
    }
}
