package com.bs.approval;

import com.bs.approval.infrastructure.identity.SpringPasswordHasher;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;

import static org.junit.jupiter.api.Assertions.*;

class PasswordHasherTest {
    private final SpringPasswordHasher passwords =
            new SpringPasswordHasher(PasswordEncoderFactories.createDelegatingPasswordEncoder());

    @Test
    void hashesAreSaltedAndOnlyCorrectPasswordMatches() {
        String raw = "Test-only-password-123";
        String first = passwords.hash(raw);
        String second = passwords.hash(raw);
        assertTrue(first.startsWith("{bcrypt}"));
        assertNotEquals(raw, first);
        assertNotEquals(first, second);
        assertTrue(passwords.matches(raw, first));
        assertFalse(passwords.matches("incorrect-password", first));
    }

    @Test
    void passwordPolicyCountsUtf8BytesAndDoesNotTruncate() {
        assertThrows(IllegalArgumentException.class, () -> passwords.hash(null));
        assertThrows(IllegalArgumentException.class, () -> passwords.hash("short"));
        assertThrows(IllegalArgumentException.class, () -> passwords.hash("        "));
        assertThrows(IllegalArgumentException.class, () -> passwords.hash("密".repeat(25)));
        assertTrue(passwords.matches("密".repeat(24), passwords.hash("密".repeat(24))));
        String boundary = "x".repeat(72);
        String hash = passwords.hash(boundary);
        assertTrue(passwords.matches(boundary, hash));
        assertFalse(passwords.matches(boundary + "extra", hash));
    }

    @Test
    void missingMalformedOrUnsupportedCredentialsAreRejected() {
        assertFalse(passwords.matches(null, "anything"));
        assertFalse(passwords.matches("some-password", null));
        assertFalse(passwords.matches("some-password", "{noop}some-password"));
        assertFalse(passwords.matches("some-password", "{bcrypt}broken"));
    }
}
