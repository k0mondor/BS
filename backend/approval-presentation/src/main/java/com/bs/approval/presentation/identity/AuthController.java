package com.bs.approval.presentation.identity;
import com.bs.approval.application.identity.AuthService;
import com.bs.approval.domain.identity.UserAccount;
import com.bs.approval.shared.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("mysql")
@RequestMapping("/api/v1")
public class AuthController {
    private final AuthService auth;
    private final boolean secure;
    private final com.bs.approval.domain.identity.LoginLimiter limiter;
    public AuthController(AuthService auth, com.bs.approval.domain.identity.LoginLimiter limiter,
            @Value("${approval.auth.secure-cookie:true}") boolean secure) {
        this.auth=auth; this.secure=secure; this.limiter=limiter;
    }
    @GetMapping("/auth/csrf")
    public ApiResponse<Map<String,String>> csrf(CsrfToken token) {
        return ok(Map.of("token",token.getToken(),"headerName",token.getHeaderName()));
    }
    @PostMapping("/auth/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request, jakarta.servlet.http.HttpServletRequest servlet) {
        limiter.check(request.username(), servlet.getRemoteAddr());
        return grant(auth.login(request.username(),request.password()));
    }
    @PostMapping("/auth/refresh")
    public ResponseEntity<?> refresh(@CookieValue(name="BS_REFRESH",required=false) String refresh) {
        return grant(auth.refresh(refresh));
    }
    @PostMapping("/auth/logout")
    public ResponseEntity<?> logout(Authentication principal) {
        auth.logout((String)principal.getDetails());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE,cookie("",Duration.ZERO))
                .body(ok(Map.of("loggedOut",true)));
    }
    @GetMapping("/me")
    public ApiResponse<Me> me(Authentication principal) {
        var user=auth.current((String)principal.getDetails(),principal.getName());
        return ok(Me.from(user));
    }
    private ResponseEntity<?> grant(AuthService.Grant grant) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store")
                .header(HttpHeaders.SET_COOKIE,cookie(grant.refreshToken(),Duration.between(Instant.now(),grant.refreshExpiresAt())))
                .body(ok(Map.of("accessToken",grant.accessToken(),"tokenType","Bearer","expiresIn",900)));
    }
    private String cookie(String value,Duration age) {
        return ResponseCookie.from("BS_REFRESH",value).httpOnly(true).secure(secure).sameSite("Strict")
                .path("/api/v1/auth").maxAge(age).build().toString();
    }
    private <T> ApiResponse<T> ok(T value) { return ApiResponse.success(value,UUID.randomUUID().toString()); }
    public record LoginRequest(@NotBlank @Size(max=64) @Pattern(regexp="[A-Za-z0-9][A-Za-z0-9._-]{2,63}") String username,@NotBlank @Size(max=72) String password) {
        @Override public String toString() { return "LoginRequest[redacted]"; }
    }
    public record Me(String id,String username,String displayName,String departmentId,String status,Set<String> roles) {
        static Me from(UserAccount u) {
            return new Me(Long.toString(u.id()),u.username(),u.displayName(),
                    u.departmentId()==null?null:u.departmentId().toString(),u.status().name(),u.roleCodes());
        }
    }
}
