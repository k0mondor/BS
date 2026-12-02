package com.bs.approval.config;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
            org.springframework.beans.factory.ObjectProvider<org.springframework.security.oauth2.jwt.JwtDecoder> decoder,
            org.springframework.beans.factory.ObjectProvider<com.bs.approval.application.identity.AuthService> services,
            @org.springframework.beans.factory.annotation.Value("${approval.auth.origins:http://localhost:5173,http://127.0.0.1:5173}") String origins,
            @org.springframework.beans.factory.annotation.Value("${approval.auth.secure-cookie:true}") boolean secureCookie) throws Exception {
        var csrf = new org.springframework.security.web.csrf.CookieCsrfTokenRepository();
        csrf.setCookieCustomizer(cookie -> cookie.secure(secureCookie).httpOnly(true).sameSite("Strict").path("/"));
        http.addFilterBefore(new RequestGuard(java.util.Set.of(origins.split(","))),
                org.springframework.security.web.csrf.CsrfFilter.class);
        http.csrf(config -> config.csrfTokenRepository(csrf))
            .sessionManagement(config -> config.sessionCreationPolicy(
                org.springframework.security.config.http.SessionCreationPolicy.STATELESS))
            .logout(AbstractHttpConfigurer::disable);
        if (decoder.getIfAvailable() != null) {
            http.oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.decoder(decoder.getObject())
                .jwtAuthenticationConverter(token -> {
                    try {
                        var user = services.getObject().current(token.getClaimAsString("sid"), token.getSubject());
                        var principal = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                            user.username(), null, user.roleCodes().stream()
                                .map(r -> new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + r)).toList());
                        principal.setDetails(token.getClaimAsString("sid"));
                        return principal;
                    } catch (com.bs.approval.domain.identity.AuthFailure e) {
                        throw new org.springframework.security.authentication.BadCredentialsException("会话已失效");
                    }
                })));
        }
        // 仅放行明确声明的端点；未知业务入口继续默认拒绝。
        return http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/api/v1/system/status").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/csrf").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/departments").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register").permitAll()
                        .requestMatchers("/api/v1/admin/fixed-approval-policy", "/api/v1/admin/users/**").hasRole("SYSTEM_ADMIN")
                        .requestMatchers("/api/v1/applications/travel", "/api/v1/applications/travel/**").authenticated()
                        .requestMatchers("/api/v1/applications/purchase", "/api/v1/applications/purchase/**",
                                "/api/v1/applications/reimbursement", "/api/v1/applications/reimbursement/**",
                                "/api/v1/applications/*/attachments", "/api/v1/applications/*/attachments/*",
                                "/api/v1/applications/*/copy", "/api/v1/applications/*/withdraw", "/api/v1/applications/*/history").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/attachments/*/content").authenticated()
                        .requestMatchers("/api/v1/receipt-ocr/*", "/api/v1/receipt-ocr/*/confirm").authenticated()
                        .requestMatchers("/api/v1/tasks", "/api/v1/tasks/**", "/api/v1/notifications", "/api/v1/notifications/**").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login", "/api/v1/auth/refresh").permitAll()
                        .requestMatchers("/api/v1/me", "/api/v1/auth/logout").authenticated()
                        .anyRequest().denyAll())
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(
                        (request, response, exception) -> response.sendError(HttpServletResponse.SC_UNAUTHORIZED)))
                .build();
    }
}
