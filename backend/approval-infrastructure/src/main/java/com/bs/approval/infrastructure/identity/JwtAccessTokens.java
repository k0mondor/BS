package com.bs.approval.infrastructure.identity;
import com.bs.approval.domain.identity.*;
import java.time.Instant;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;

@Component
@Profile("mysql")
public class JwtAccessTokens implements AccessTokens {
    private final JwtEncoder encoder;
    public JwtAccessTokens(JwtEncoder encoder) { this.encoder=encoder; }
    public String issue(UserAccount user,String sessionId) {
        Instant now=Instant.now();
        var claims=JwtClaimsSet.builder().issuer("bs-approval").audience(List.of("bs-web"))
                .subject(user.username()).issuedAt(now).expiresAt(now.plusSeconds(900))
                .claim("uid",Long.toString(user.id())).claim("sid",sessionId).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
    }
}
