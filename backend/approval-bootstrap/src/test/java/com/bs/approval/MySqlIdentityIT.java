package com.bs.approval;

import com.bs.approval.domain.identity.AccountStatus;
import com.bs.approval.domain.identity.PasswordHasher;
import com.bs.approval.domain.identity.UserAccountRepository;
import com.bs.approval.infrastructure.identity.LocalDemoDataInitializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {"approval.reminders.enabled=false","approval.demo.enabled=false", "approval.auth.secret=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXowMTIzNDU2Nzg="})
@ActiveProfiles({"mysql", "local"})
@Testcontainers
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
class MySqlIdentityIT {
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired com.bs.approval.application.identity.AuthService auth;
    @Autowired org.springframework.security.oauth2.jwt.JwtEncoder encoder;
    @Autowired com.bs.approval.application.identity.RegistrationService registrations;
    @Autowired com.bs.approval.application.travel.TravelService travel;

    private String loginSession(String username) {
        auth.login(username, "Demo-test-password-123");
        return jdbc.queryForObject("""
                SELECT s.session_id FROM login_session s JOIN user_account u ON u.id=s.user_id
                WHERE u.username=?
                """, String.class, username);
    }

    private com.bs.approval.domain.travel.TravelDraft draft(String title) {
        return new com.bs.approval.domain.travel.TravelDraft(title, "上海", "北京",
                java.time.LocalDateTime.of(2026, 12, 2, 23, 0),
                java.time.LocalDateTime.of(2026, 12, 3, 1, 0),
                "客户拜访", null, "高铁", 12345L, null);
    }

    @Test
    void travelCrudValidatesOwnershipVersionStatusAndCascadingDeletion() {
        initializer.initialize("Demo-test-password-123");
        String employee = loginSession("demo.employee");
        String admin = loginSession("demo.admin");
        var created = travel.create(employee, "demo.employee", draft("  差旅测试  "));
        assertEquals("差旅测试", created.draft().title());
        assertEquals(2L, created.draft().durationDays());
        assertEquals(0L, created.version());
        var forbidden = assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.detail(admin, "demo.admin", created.id()));
        assertEquals(com.bs.approval.domain.travel.TravelFailure.Kind.NOT_FOUND, forbidden.kind());
        assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.update(admin, "demo.admin", created.id(), 0, draft("越权")));
        assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.delete(admin, "demo.admin", created.id(), 0));
        var updated = travel.update(employee, "demo.employee", created.id(), 0, draft("更新"));
        assertEquals(1L, updated.version());
        assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.update(employee, "demo.employee", created.id(), 0, draft("旧版本")));
        assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.delete(employee, "demo.employee", created.id(), 0));
        jdbc.update("UPDATE approval_application SET status='IN_REVIEW' WHERE id=?", created.id());
        assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.update(employee, "demo.employee", created.id(), 1, draft("非草稿")));
        assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.delete(employee, "demo.employee", created.id(), 1));
        jdbc.update("UPDATE approval_application SET status='DRAFT' WHERE id=?", created.id());
        travel.delete(employee, "demo.employee", created.id(), 1);
        assertEquals(0L, count("approval_application"));
        assertEquals(0L, count("travel_detail"));
    }

    @Test
    void travelConcurrentUpdatesHaveOneWinnerAndDetailFailureRollsBackMainRow() throws Exception {
        initializer.initialize("Demo-test-password-123");
        String session = loginSession("demo.employee");
        String id = travel.create(session, "demo.employee", draft("原始")).id();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var gate = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> attempt = () -> {
                gate.await();
                try {
                    travel.update(session, "demo.employee", id, 0, draft("并发保存"));
                    return true;
                } catch (com.bs.approval.domain.travel.TravelFailure conflict) {
                    assertEquals(com.bs.approval.domain.travel.TravelFailure.Kind.CONFLICT, conflict.kind());
                    return false;
                }
            };
            var first = pool.submit(attempt);
            var second = pool.submit(attempt);
            gate.countDown();
            assertNotEquals(first.get(15, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(15, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertEquals(1L, travel.detail(session, "demo.employee", id).version());
        // 在真实数据库注入明细写入故障，确认之前已更新的主表也会回滚。
        jdbc.execute("ALTER TABLE travel_detail ADD CONSTRAINT ck_test_detail_failure CHECK (notes IS NULL OR notes <> 'FAIL')");
        try {
            var failedDraft = new com.bs.approval.domain.travel.TravelDraft("不应保存", null, null,
                    null, null, null, null, null, 0L, "FAIL");
            assertThrows(org.springframework.dao.DataAccessException.class,
                    () -> travel.update(session, "demo.employee", id, 1, failedDraft));
            assertThrows(org.springframework.dao.DataAccessException.class,
                    () -> travel.create(session, "demo.employee", failedDraft));
            var unchanged = travel.detail(session, "demo.employee", id);
            assertEquals(1L, unchanged.version());
            assertEquals("并发保存", unchanged.draft().title());
            assertEquals(1L, count("approval_application"));
            assertEquals(1L, count("travel_detail"));
        } finally {
            jdbc.execute("ALTER TABLE travel_detail DROP CHECK ck_test_detail_failure");
        }
    }

    @Test
    void travelPaginationUsesOwnerIndexesAndActiveAccountRules() {
        initializer.initialize("Demo-test-password-123");
        String employee = loginSession("demo.employee");
        String admin = loginSession("demo.admin");
        for (int i = 0; i < 4; i++) travel.create(employee, "demo.employee", draft("草稿" + i));
        travel.create(admin, "demo.admin", draft("管理员自己的草稿"));
        var first = travel.list(employee, "demo.employee", "DRAFT", 1, 2);
        var second = travel.list(employee, "demo.employee", "DRAFT", 2, 2);
        assertTrue(first.hasNext());
        assertFalse(second.hasNext());
        assertEquals(2, first.items().size());
        assertEquals(2, second.items().size());
        assertTrue(java.util.Collections.disjoint(first.items(), second.items()));
        assertEquals(4, travel.list(employee, "demo.employee", null, 1, 100).items().size());
        assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.list(employee, "demo.employee", "UNKNOWN", 1, 20));
        long owner = users.findByUsername("demo.employee").orElseThrow().id();
        // 小样本优化器可能合理选择全表扫描；强制候选索引验证其能满足排序且无 filesort。
        for (String index : java.util.List.of("idx_application_owner_updated", "idx_application_owner_status_updated")) {
            String filter = index.contains("status") ? " AND status='DRAFT'" : "";
            var plan = jdbc.queryForMap("EXPLAIN SELECT id,updated_at FROM approval_application FORCE INDEX ("
                    + index + ") WHERE owner_id=?" + filter + " ORDER BY updated_at DESC,id DESC LIMIT 20", owner);
            assertEquals(index, plan.get("key"));
            assertFalse(String.valueOf(plan.get("Extra")).contains("filesort"));
        }
        long rd = users.findByUsername("demo.employee").orElseThrow().departmentId();
        jdbc.update("UPDATE department SET status='DISABLED' WHERE id=?", rd);
        assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.create(employee, "demo.employee", draft("部门停用")));
        jdbc.update("UPDATE department SET status='ACTIVE' WHERE id=?", rd);
        registrations.register("pending.travel", "pending.travel@example.invalid", "待确认", "Demo-test-password-123", rd);
        String pending = loginSession("pending.travel");
        assertThrows(com.bs.approval.domain.travel.TravelFailure.class,
                () -> travel.create(pending, "pending.travel", draft("待确认")));
    }

    @Test
    void travelHttpRejectsMissingAuthCsrfInvalidMoneyDatesAndMissingVersion() throws Exception {
        initializer.initialize("Demo-test-password-123");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/applications/travel"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        String token = auth.login("demo.employee", "Demo-test-password-123").accessToken();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/applications/travel")
                .contentType("application/json").content("{}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        var created = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/applications/travel")
                .header("Authorization", "Bearer " + token)
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .contentType("application/json").content("{}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated())
                .andReturn();
        String id = json.readTree(created.getResponse().getContentAsString()).path("data").path("application").path("id").asText();
        for (String invalid : java.util.List.of("{\"budgetCents\":-1}", "{\"budgetCents\":1.5}",
                "{\"startAt\":\"2026-12-03T00:00:00\",\"endAt\":\"2026-12-02T00:00:00\"}",
                "{\"title\":\"" + "a".repeat(201) + "\"}")) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/applications/travel")
                    .header("Authorization", "Bearer " + token)
                    .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                    .contentType("application/json").content(invalid))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/applications/travel/" + id)
                .header("Authorization", "Bearer " + token)
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .contentType("application/json").content("{\"draft\":{}}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertEquals(1L, count("approval_application"));
    }

    @Test
    void concurrentConfirmationCreatesOneAuditAndRemovedAdminRoleIsRejected() throws Exception {
        initializer.initialize("Demo-test-password-123");
        long rd = jdbc.queryForObject("SELECT id FROM department WHERE code='RD'", Long.class);
        long userId = Long.parseLong(registrations.register("confirm.race", "confirm@example.invalid",
                "并发确认", "New-test-password-123", rd));
        auth.login("demo.admin", "Demo-test-password-123");
        String sessionId = jdbc.queryForObject("SELECT session_id FROM login_session", String.class);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var gate = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> attempt = () -> {
                gate.await();
                try {
                    registrations.confirm(sessionId, "demo.admin", userId, rd, "已核实");
                    return true;
                } catch (com.bs.approval.domain.identity.IdentityFailure conflict) {
                    assertEquals(com.bs.approval.domain.identity.IdentityFailure.Kind.CONFLICT, conflict.kind());
                    return false;
                }
            };
            var first = pool.submit(attempt);
            var second = pool.submit(attempt);
            gate.countDown();
            assertNotEquals(first.get(15, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(15, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertEquals(1L, count("department_confirmation_audit"));
        assertEquals(1, users.findByUsername("confirm.race").orElseThrow().authVersion());
        jdbc.update("DELETE FROM user_role WHERE role_id=(SELECT id FROM `role` WHERE role_code='SYSTEM_ADMIN')");
        var denied = assertThrows(com.bs.approval.domain.identity.IdentityFailure.class,
                () -> registrations.pending(sessionId, "demo.admin", 1, 20));
        assertEquals(com.bs.approval.domain.identity.IdentityFailure.Kind.FORBIDDEN, denied.kind());
    }

    @Test
    // csrf() 测试辅助器会替换过滤器内的令牌仓库；真实 Cookie 流程使用全新的应用上下文。
    @org.springframework.test.annotation.DirtiesContext(methodMode = org.springframework.test.annotation.DirtiesContext.MethodMode.BEFORE_METHOD)
    void registrationRequiresRealCsrfCookieAndMatchingHeader() throws Exception {
        long rd = jdbc.queryForObject("SELECT id FROM department WHERE code='RD'", Long.class);
        String body = json.writeValueAsString(java.util.Map.of("username", "csrf.user", "email", "csrf@example.invalid",
                "displayName", "测试", "password", "New-test-password-123", "requestedDepartmentId", Long.toString(rd)));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/register")
                .contentType("application/json").content(body))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/auth/csrf"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse();
        var csrf = json.readTree(response.getContentAsString()).path("data");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/register")
                .cookie(response.getCookies()).header(csrf.path("headerName").asText(), csrf.path("token").asText())
                .contentType("application/json").content(body))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated());
        assertEquals(1L, count("user_account"));
    }

    @Test
    void registrationAndAdminConfirmationAreTransactionalAndRevokeOldSession() throws Exception {
        initializer.initialize("Demo-test-password-123");
        long rd = jdbc.queryForObject("SELECT id FROM department WHERE code='RD'", Long.class);
        var request = java.util.Map.of("username", "new.employee", "email", "New.Employee@Example.invalid",
                "displayName", "新员工", "password", "New-test-password-123", "requestedDepartmentId", Long.toString(rd));
        var created = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/register")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .contentType("application/json").content(json.writeValueAsString(request)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated()).andReturn();
        String id = json.readTree(created.getResponse().getContentAsString()).path("data").path("id").asText();
        var pending = users.findByUsername("new.employee").orElseThrow();
        assertEquals(AccountStatus.PENDING_DEPARTMENT, pending.status());
        assertNull(pending.departmentId());
        assertEquals(java.util.Set.of("EMPLOYEE"), pending.roleCodes());
        assertEquals("new.employee@example.invalid", pending.emailNormalized());
        var pendingLogin = auth.login("new.employee", "New-test-password-123");
        var employeeLogin = auth.login("demo.employee", "Demo-test-password-123");
        var confirmation = json.writeValueAsString(java.util.Map.of("departmentId", Long.toString(rd), "reason", "已核实部门"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/admin/users/" + id + "/confirm-department")
                .header("Authorization", "Bearer " + employeeLogin.accessToken())
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .contentType("application/json").content(confirmation))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        var admin = auth.login("demo.admin", "Demo-test-password-123");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/admin/users/pending")
                .header("Authorization", "Bearer " + admin.accessToken()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.items[0].id").value(id));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/admin/users/" + id + "/confirm-department")
                .header("Authorization", "Bearer " + admin.accessToken())
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .contentType("application/json").content(confirmation))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var confirmed = users.findByUsername("new.employee").orElseThrow();
        assertEquals(AccountStatus.ACTIVE, confirmed.status());
        assertEquals(1, confirmed.authVersion());
        assertEquals(1L, count("department_confirmation_audit"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me")
                .header("Authorization", "Bearer " + pendingLogin.accessToken()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        assertThrows(com.bs.approval.domain.identity.AuthFailure.class, () -> auth.refresh(pendingLogin.refreshToken()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/admin/users/" + id + "/confirm-department")
                .header("Authorization", "Bearer " + admin.accessToken())
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .contentType("application/json").content(confirmation))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        assertEquals(1L, count("department_confirmation_audit"));
    }

    @Test
    void duplicateInvalidAndConcurrentRegistrationCannotCreatePartialOrPrivilegedAccounts() throws Exception {
        long rd = jdbc.queryForObject("SELECT id FROM department WHERE code='RD'", Long.class);
        registrations.register("same.user", "Same@Example.invalid", "测试", "New-test-password-123", rd);
        assertThrows(com.bs.approval.domain.identity.IdentityFailure.class,
                () -> registrations.register("SAME.USER", "other@example.invalid", "测试", "New-test-password-123", rd));
        assertThrows(com.bs.approval.domain.identity.IdentityFailure.class,
                () -> registrations.register("other.user", "same@example.invalid", "测试", "New-test-password-123", rd));
        assertThrows(com.bs.approval.domain.identity.IdentityFailure.class,
                () -> registrations.register("bad.user", "bad@example.invalid", "测试", "New-test-password-123", 999999));
        jdbc.update("UPDATE department SET status='DISABLED' WHERE id=?", rd);
        assertThrows(com.bs.approval.domain.identity.IdentityFailure.class,
                () -> registrations.register("bad.user", "bad@example.invalid", "测试", "New-test-password-123", rd));
        jdbc.update("UPDATE department SET status='ACTIVE' WHERE id=?", rd);
        assertThrows(IllegalArgumentException.class,
                () -> registrations.register("bad.user", "bad@example.invalid", "测试", "short", rd));
        assertEquals(1L, count("user_account"));
        assertEquals(1L, count("user_role"));
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var gate = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> attempt = () -> {
                gate.await();
                try { registrations.register("race.user", "race@example.invalid", "测试", "New-test-password-123", rd); return true; }
                catch (com.bs.approval.domain.identity.IdentityFailure conflict) {
                    assertEquals(com.bs.approval.domain.identity.IdentityFailure.Kind.CONFLICT, conflict.kind());
                    return false;
                }
            };
            var first = pool.submit(attempt);
            var second = pool.submit(attempt);
            gate.countDown();
            assertNotEquals(first.get(15, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(15, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertEquals(2L, count("user_account"));
        assertEquals(2L, count("user_role"));
    }

    @Test
    void invalidJwtOriginAndRefreshCookieAreRejected() throws Exception {
        initializer.initialize("Demo-test-password-123");
        var grant = auth.login("demo.employee", "Demo-test-password-123");
        String badSignature = grant.accessToken().substring(0, grant.accessToken().lastIndexOf('.') + 1)
                + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me")
                .header("Authorization", "Bearer " + badSignature))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        var now = java.time.Instant.now();
        var claims = org.springframework.security.oauth2.jwt.JwtClaimsSet.builder().issuer("bs-approval")
                .audience(java.util.List.of("wrong-audience")).subject("demo.employee").claim("sid","missing")
                .issuedAt(now).expiresAt(now.plusSeconds(900)).build();
        String wrongAudience = encoder.encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
                org.springframework.security.oauth2.jwt.JwsHeader.with(org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256).build(),
                claims)).getTokenValue();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me")
                .header("Authorization", "Bearer " + wrongAudience))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/refresh")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/login")
                .header("Origin","https://untrusted.example")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .contentType("application/json").content("{\"username\":\"demo.employee\",\"password\":\"Demo-test-password-123\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
    }

    @Test
    void concurrentRefreshHasOnlyOneWinner() throws Exception {
        initializer.initialize("Demo-test-password-123");
        var grant = auth.login("demo.employee", "Demo-test-password-123");
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var gate = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> attempt = () -> {
                gate.await();
                try { auth.refresh(grant.refreshToken()); return true; }
                catch (com.bs.approval.domain.identity.AuthFailure rejected) { return false; }
            };
            var first = pool.submit(attempt);
            var second = pool.submit(attempt);
            gate.countDown();
            assertNotEquals(first.get(15, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(15, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test
    void loginRefreshLogoutAndDisabledAccount() throws Exception {
        initializer.initialize("Demo-test-password-123");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/login")
                .contentType("application/json").content("{\"username\":\"demo.employee\",\"password\":\"Demo-test-password-123\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/login")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .contentType("application/json").content("{\"username\":\"demo.employee\",\"password\":\"Demo-test-password-123\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        String token = json.readTree(result.getResponse().getContentAsString()).path("data").path("accessToken").asText();
        assertTrue(result.getResponse().getHeader("Set-Cookie").contains("HttpOnly"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me")
                .header("Authorization", "Bearer " + token))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.username").value("demo.employee"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.passwordHash").doesNotExist());
        var grant = auth.login("demo.employee", "Demo-test-password-123");
        auth.refresh(grant.refreshToken());
        assertThrows(com.bs.approval.domain.identity.AuthFailure.class, () -> auth.refresh(grant.refreshToken()));
        assertThrows(com.bs.approval.domain.identity.AuthFailure.class, () -> auth.login("demo.employee", "wrong-password"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/logout")
                .header("Authorization", "Bearer " + token)
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me")
                .header("Authorization", "Bearer " + token))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        jdbc.update("UPDATE user_account SET status='DISABLED' WHERE username='demo.employee'");
        assertThrows(com.bs.approval.domain.identity.AuthFailure.class, () -> auth.login("demo.employee", "Demo-test-password-123"));
    }
    // 独立容器，无宿主机数据卷，不使用用户的 bs_approval 数据库。
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse(
            System.getProperty("test.mysql.image", "mysql:8.0.36")).asCompatibleSubstituteFor("mysql"))
            .withDatabaseName("identity_test")
            .withUsername("identity_test")
            .withPassword("test-only-container-password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired UserAccountRepository users;
    @Autowired PasswordHasher passwords;
    @Autowired LocalDemoDataInitializer initializer;
    @Autowired Flyway flyway;

    @BeforeEach
    void resetOnlyIsolatedTestDatabase() {
        jdbc.update("DELETE FROM receipt_warning");
        jdbc.update("DELETE FROM receipt_fingerprint");
        jdbc.update("DELETE FROM receipt_identity");
        jdbc.update("DELETE FROM task_reminder");
        jdbc.update("DELETE FROM task_delegation");
        jdbc.update("DELETE FROM task_delegation_request");
        jdbc.update("DELETE FROM approval_vote");
        jdbc.update("DELETE FROM fixed_rule_audit");
        jdbc.update("DELETE FROM fixed_rule_group");
        jdbc.update("UPDATE current_travel_rule SET version_id=1 WHERE id=1");
        jdbc.update("UPDATE travel_rule_version SET finance_user_id=NULL,leader_user_id=NULL");
        jdbc.update("DELETE FROM approval_application");
        jdbc.update("DELETE FROM department_confirmation_audit");
        jdbc.update("DELETE FROM login_session");
        jdbc.update("UPDATE department SET manager_user_id = NULL, status = 'ACTIVE'");
        jdbc.update("DELETE FROM user_role");
        jdbc.update("DELETE FROM user_account");
        jdbc.update("UPDATE `role` SET status = 'ACTIVE'");
    }

    @Test
    void migrationsSeedReferenceDataAndCanRunAgain() {
        assertEquals(3L, count("department"));
        assertEquals(5L, count("`role`"));
        assertEquals(0L, count("user_account"));
        assertTrue(flyway.validateWithResult().validationSuccessful);
        assertEquals(0, flyway.migrate().migrationsExecuted);
    }

    @Test
    void seededAccountsCanBeLoadedWithCurrentRolesAndHashedPasswords() {
        assertEquals(LocalDemoDataInitializer.Result.CREATED, initializer.initialize("Demo-test-password-123"));
        var manager = users.findByUsername("  DEMO.MANAGER  ").orElseThrow();
        assertEquals(AccountStatus.ACTIVE, manager.status());
        assertEquals(java.util.Set.of("EMPLOYEE", "DEPARTMENT_MANAGER"), manager.roleCodes());
        assertTrue(passwords.matches("Demo-test-password-123", manager.passwordHash()));
        assertFalse(manager.toString().contains(manager.passwordHash()));
        assertTrue(users.findByUsername("missing").isEmpty());
        assertTrue(users.findByUsername(null).isEmpty());
        assertTrue(users.findByUsername(" ' OR 1=1 --").isEmpty());
        assertEquals(manager.id(), jdbc.queryForObject(
                "SELECT manager_user_id FROM department WHERE code = 'RD'", Long.class));
        jdbc.update("UPDATE `role` SET status = 'DISABLED' WHERE role_code = 'DEPARTMENT_MANAGER'");
        assertEquals(java.util.Set.of("EMPLOYEE"), users.findByUsername("demo.manager").orElseThrow().roleCodes());
        jdbc.update("UPDATE user_account SET status = 'DISABLED' WHERE id = ?", manager.id());
        assertEquals(AccountStatus.DISABLED, users.findByUsername("demo.manager").orElseThrow().status());
    }

    @Test
    void rerunNeverDuplicatesResetsPasswordOrGrantsMoreRoles() {
        initializer.initialize("Demo-test-password-123");
        String original = users.findByUsername("demo.admin").orElseThrow().passwordHash();
        jdbc.update("DELETE FROM user_role WHERE role_id = (SELECT id FROM `role` WHERE role_code = 'SYSTEM_ADMIN')");
        assertEquals(LocalDemoDataInitializer.Result.SKIPPED_EXISTING_USERS,
                initializer.initialize("Another-test-password-456"));
        assertEquals(5L, count("user_account"));
        assertEquals(original, users.findByUsername("demo.admin").orElseThrow().passwordHash());
        assertEquals(java.util.Set.of("EMPLOYEE"), users.findByUsername("demo.admin").orElseThrow().roleCodes());
    }

    @Test
    void constraintsRejectDuplicatesInvalidReferencesAndInvalidStates() {
        initializer.initialize("Demo-test-password-123");
        var employee = users.findByUsername("demo.employee").orElseThrow();
        String hash = employee.passwordHash();
        long department = employee.departmentId();
        assertThrows(DataIntegrityViolationException.class,
                () -> insert("DEMO.EMPLOYEE", "other@example.invalid", hash, department, "ACTIVE"));
        assertThrows(DataIntegrityViolationException.class,
                () -> insert("other", "DEMO.EMPLOYEE@EXAMPLE.INVALID", hash, department, "ACTIVE"));
        assertThrows(DataIntegrityViolationException.class,
                () -> insert("bad-department", "bad@example.invalid", hash, 999999L, "ACTIVE"));
        assertCheckViolation(
                () -> insert("active-no-department", "active@example.invalid", hash, null, "ACTIVE"));
        assertCheckViolation(
                () -> insert("plaintext", "plaintext@example.invalid", "plain-password", department, "ACTIVE"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO user_role (user_id, role_id) SELECT user_id, role_id FROM user_role LIMIT 1"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO user_role (user_id, role_id) VALUES (?, ?)", employee.id(), 999999L));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("DELETE FROM department WHERE id = ?", department));
        insert("pending", "pending@example.invalid", hash, null, "PENDING_DEPARTMENT");
        assertNull(users.findByUsername("pending").orElseThrow().departmentId());
    }

    @Test
    void invalidConfigurationAndMidwayFailureLeaveNoPartialUsers() {
        assertThrows(IllegalArgumentException.class, () -> initializer.initialize(""));
        assertEquals(0L, count("user_account"));
        jdbc.update("UPDATE `role` SET status = 'DISABLED' WHERE role_code = 'FINANCE_APPROVER'");
        assertThrows(RuntimeException.class, () -> initializer.initialize("Demo-test-password-123"));
        assertEquals(0L, count("user_account"));
        assertEquals(0L, count("user_role"));
        assertNull(jdbc.queryForObject("SELECT manager_user_id FROM department WHERE code = 'RD'", Long.class));
    }

    @Test
    void existingNonDemoUsersAreNeverModified() {
        insert("existing", "existing@example.invalid", passwords.hash("Existing-password-123"), null, "PENDING_DEPARTMENT");
        assertEquals(LocalDemoDataInitializer.Result.SKIPPED_EXISTING_USERS,
                initializer.initialize("Demo-test-password-123"));
        assertEquals(1L, count("user_account"));
        assertEquals(0L, count("user_role"));
    }

    private long count(String table) {
        // 表名仅由本测试源码中的常量提供。
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private void assertCheckViolation(org.junit.jupiter.api.function.Executable action) {
        var failure = assertThrows(org.springframework.dao.DataAccessException.class, action);
        // MySQL CHECK 错误为 HY000 / 3819，不同驱动不一定映射成 DataIntegrityViolationException。
        var sql = assertInstanceOf(java.sql.SQLException.class, failure.getMostSpecificCause());
        assertEquals(3819, sql.getErrorCode());
    }

    private void insert(String username, String email, String hash, Long department, String status) {
        jdbc.update("""
                INSERT INTO user_account (username, email_normalized, display_name, password_hash, department_id, status)
                VALUES (?, ?, 'test user', ?, ?, ?)
                """, username, email, hash, department, status);
    }
}
