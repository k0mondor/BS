package com.bs.approval.config;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.util.Base64;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;

@Configuration
@Profile("mysql")
public class JwtConfig {
    @Bean SecretKeySpec jwtKey(@Value("${approval.auth.secret}") String encoded) {
        byte[] key=Base64.getDecoder().decode(encoded);
        if(key.length<32) throw new IllegalArgumentException("JWT 密钥至少 32 随机字节，使用 Base64 配置");
        return new SecretKeySpec(key,"HmacSHA256");
    }
    @Bean JwtEncoder jwtEncoder(SecretKeySpec key) { return new NimbusJwtEncoder(new ImmutableSecret<>(key)); }
    @Bean JwtDecoder jwtDecoder(SecretKeySpec key) {
        var decoder=NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        OAuth2TokenValidator<Jwt> audience=jwt -> jwt.getAudience().contains("bs-web")
                && jwt.getSubject()!=null && jwt.getClaimAsString("sid")!=null && jwt.getExpiresAt()!=null
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer("bs-approval"),audience));
        return decoder;
    }
}
