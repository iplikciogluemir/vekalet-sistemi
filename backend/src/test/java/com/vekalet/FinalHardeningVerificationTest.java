package com.vekalet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vekalet.audit.AuditEventRepository;
import com.vekalet.audit.AuditEventType;
import com.vekalet.audit.AuditService;
import com.vekalet.config.AuthRateLimiter;
import com.vekalet.config.JwtService;
import com.vekalet.config.TokenRevocationService;
import com.vekalet.config.TotpService;
import com.vekalet.delegation.DelegationDtos.GraphNode;
import com.vekalet.delegation.DelegationService;
import com.vekalet.delegation.store.DelegationEntity;
import com.vekalet.delegation.store.DelegationJpaRepository;
import com.vekalet.organization.OrganizationDtos.UpdateOrganizationSettingsRequest;
import com.vekalet.organization.OrganizationService;
import com.vekalet.outbox.OutboxEventEntity;
import com.vekalet.outbox.OutboxEventRepository;
import com.vekalet.outbox.OutboxProcessor;
import com.vekalet.outbox.OutboxService;
import com.vekalet.user.BootstrapAdminInitializer;
import com.vekalet.user.PasswordResetTokenEntity;
import com.vekalet.user.PasswordResetTokenRepository;
import com.vekalet.user.RefreshTokenEntity;
import com.vekalet.user.RefreshTokenRepository;
import com.vekalet.user.RoleName;
import com.vekalet.user.RoleRepository;
import com.vekalet.user.TokenCleanupJob;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserRepository;
import com.vekalet.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end automated regression suite covering all P0/P1/P2/P3 hardening items
 * from the final production readiness checklist.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FinalHardeningVerificationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserService userService;
    @Autowired private OrganizationService organizationService;
    @Autowired private DelegationService delegationService;
    @Autowired private DelegationJpaRepository delegationJpaRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private OutboxProcessor outboxProcessor;
    @Autowired private OutboxService outboxService;
    @Autowired private AuditEventRepository auditEventRepository;
    @Autowired private AuditService auditService;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private PasswordResetTokenRepository passwordResetTokenRepository;
    @Autowired private TokenRevocationService tokenRevocationService;
    @Autowired private TokenCleanupJob tokenCleanupJob;
    @Autowired private InMemoryDelegationGraphGateway graphGateway;
    @Autowired private AuthRateLimiter rateLimiter;
    @Autowired private JwtService jwtService;
    @Autowired private TotpService totpService;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private Clock clock;

    @BeforeEach
    void setUp() {
        delegationJpaRepository.deleteAll();
        outboxEventRepository.deleteAll();
        auditEventRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        passwordResetTokenRepository.deleteAll();
        tokenRevocationService.clear();
        userRepository.deleteAll();
        graphGateway.clear();
        rateLimiter.reset();
        var defOrg = organizationService.getOrCreateDefaultOrganization();
        organizationService.updateSettings("system", defOrg.getId(), new UpdateOrganizationSettingsRequest(true, false, 90));
    }

    @Test
    @DisplayName("P0 #1 & P1 #13: Aktif MFA /mfa/setup ile kapatilamaz, secret AES-GCM sifrelidir, kurtarma kodlari BCrypt'tir")
    void activeMfaCannotBeDisabledBySetupAndSecretsAreHardened() throws Exception {
        UserEntity user = userService.createAccountWithRole("mfa_hard", "Mfa", "Hard", "mfah@org.test", "StrongPass1!", RoleName.USER);
        String token = jwtService.generateToken(user);

        MvcResult setupRes = mockMvc.perform(post("/api/auth/mfa/setup").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode setupJson = objectMapper.readTree(setupRes.getResponse().getContentAsString());
        String rawSecret = setupJson.get("secret").asText();
        String otpAuthUri = setupJson.get("otpAuthUri").asText();
        String recoveryCode = setupJson.get("recoveryCodes").get(0).asText();

        assertThat(recoveryCode).matches("[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}");
        assertThat(otpAuthUri).contains("otpauth://totp/VekaletSistemi:mfa_hard");

        // Secret is staged in pending column (encrypted) and active mfaSecret is still null
        UserEntity staged = userRepository.findById(user.getId()).orElseThrow();
        assertThat(staged.isMfaEnabled()).isFalse();
        assertThat(staged.getMfaSecret()).isNull();
        assertThat(staged.getMfaPendingSecret()).startsWith("enc:v1:");
        assertThat(staged.getMfaPendingRecoveryHashes()).contains("$2");

        // Enable MFA
        String code = totpService.currentCode(rawSecret);
        mockMvc.perform(post("/api/auth/mfa/enable")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("totpCode", code))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnabled").value(true));

        // P0 #1: Re-calling /mfa/setup while MFA is active MUST fail with 409 and keep MFA enabled!
        mockMvc.perform(post("/api/auth/mfa/setup").header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());

        UserEntity afterSetupAttempt = userRepository.findById(user.getId()).orElseThrow();
        assertThat(afterSetupAttempt.isMfaEnabled()).isTrue();
        assertThat(afterSetupAttempt.getMfaSecret()).startsWith("enc:v1:");
        assertThat(afterSetupAttempt.getMfaLastTotpStep()).isNotNull();
    }

    @Test
    @DisplayName("P0 #2: BootstrapAdminInitializer yalnizca ADMIN yokken ortam degiskeninden ilk ADMIN'i olusturur")
    void bootstrapAdminInitializerCreatesInitialAdminIdempotently() {
        var args = new DefaultApplicationArguments();

        // Weak password (<12 chars) rejected
        var weakInit = new BootstrapAdminInitializer(
                userRepository, roleRepository, userService,
                "bootadmin", "boot@org.test", "Short1!", "Sys", "Admin");
        assertThatThrownBy(() -> weakInit.run(args)).isInstanceOf(IllegalStateException.class);

        // Item B: Placeholder CHANGE_ME password rejected even if >= 12 chars
        var placeholderInit = new BootstrapAdminInitializer(
                userRepository, roleRepository, userService,
                "bootadmin", "boot@org.test", "CHANGE_ME_STRONG_ADMIN_PASSWORD_12PLUS", "Sys", "Admin");
        assertThatThrownBy(() -> placeholderInit.run(args)).isInstanceOf(IllegalStateException.class);

        // Valid password creates ADMIN
        var validInit = new BootstrapAdminInitializer(
                userRepository, roleRepository, userService,
                "bootadmin", "boot@org.test", "SuperStrongAdminPass2026!", "Sys", "Admin");
        validInit.run(args);
        assertThat(userRepository.existsByRole_Name(RoleName.ADMIN)).isTrue();

        // Re-running is idempotent (no duplicate or error)
        validInit.run(args);
        assertThat(userRepository.findAllByOrderByIdAsc()).hasSize(1);
    }

    @Test
    @DisplayName("P0 #4: SMTP kapaliyken /password-reset/request sahte 'iletildi' donmez, 503 doner")
    void passwordResetRequestReturns503WhenMailDisabled() throws Exception {
        userService.createAccountWithRole("mail_usr", "Mail", "User", "mail@org.test", "StrongPass1!", RoleName.USER);

        mockMvc.perform(post("/api/auth/password-reset/request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", "mail@org.test"))))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    @DisplayName("P1 #5 & #6: Iptal edilen bekleyen talep onaylanamaz/reddedilemez; onayda rol ve bitis tarihi tekrar dogrulanir")
    void delegationStateMachineAndApprovalRevalidation() throws Exception {
        var defOrg = organizationService.getOrCreateDefaultOrganization();
        organizationService.updateSettings("system", defOrg.getId(), new UpdateOrganizationSettingsRequest(true, true, 90));

        UserEntity admin = userService.createAccountWithRole("sm_adm", "Sm", "Adm", "sma@org.test", "StrongPass1!", RoleName.ADMIN);
        UserEntity tl1 = userService.createAccountWithRole("sm_tl1", "Sm", "Tl1", "smt1@org.test", "StrongPass1!", RoleName.TEAM_LEAD);
        UserEntity tl2 = userService.createAccountWithRole("sm_tl2", "Sm", "Tl2", "smt2@org.test", "StrongPass1!", RoleName.TEAM_LEAD);
        UserEntity po = userService.createAccountWithRole("sm_po", "Sm", "Po", "smpo@org.test", "StrongPass1!", RoleName.PO);

        String tl1Token = jwtService.generateToken(tl1);
        String tl2Token = jwtService.generateToken(tl2);
        String adminToken = jwtService.generateToken(admin);

        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);

        // 1) Create pending delegation -> revoke -> attempt approve & reject -> both MUST fail 409
        MvcResult pending1 = mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tl1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "toUserId", po.getId(),
                                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusMinutes(5)),
                                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(2)),
                                "reason", "Revoke pending test"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String del1 = objectMapper.readTree(pending1.getResponse().getContentAsString()).get("delegationId").asText();

        mockMvc.perform(delete("/api/delegations/" + del1).header("Authorization", "Bearer " + tl1Token))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/delegations/" + del1 + "/approve").header("Authorization", "Bearer " + tl2Token))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/delegations/" + del1 + "/reject")
                        .header("Authorization", "Bearer " + tl2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Too late"))))
                .andExpect(status().isConflict());

        // 2) Create pending delegation -> reject -> attempt revoke -> MUST fail 409
        MvcResult pending2 = mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tl1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "toUserId", po.getId(),
                                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(3)),
                                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(5)),
                                "reason", "Reject then revoke test"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String del2 = objectMapper.readTree(pending2.getResponse().getContentAsString()).get("delegationId").asText();

        mockMvc.perform(post("/api/delegations/" + del2 + "/reject")
                        .header("Authorization", "Bearer " + tl2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Not needed"))))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/delegations/" + del2).header("Authorization", "Bearer " + tl1Token))
                .andExpect(status().isConflict());

        // 3) P1 #6: Pending delegation whose endDate is already in the past cannot be approved (409)
        DelegationEntity expiredPending = delegationJpaRepository.save(new DelegationEntity(
                UUID.randomUUID().toString(),
                defOrg.getId(),
                tl1.getId(),
                po.getId(),
                now.minusHours(3),
                now.minusHours(1),
                "Already expired pending",
                "PENDING_APPROVAL",
                now.minusHours(3)
        ));
        mockMvc.perform(post("/api/delegations/" + expiredPending.getId() + "/approve")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("P1 #7: Kilit suresi dolunca hatali giris sayaci sifirlanir (tek hata hemen yeniden kilitlemez)")
    void expiredLockoutResetsFailedAttemptCounter() {
        UserEntity user = userService.createAccountWithRole("lock_rst", "Lock", "Reset", "lr@org.test", "StrongPass1!", RoleName.USER);
        LocalDateTime t0 = LocalDateTime.now(clock);

        // Trigger lock at 5 failures
        for (int i = 0; i < 5; i++) {
            user.recordFailedLogin(t0, 5, 15);
        }
        assertThat(user.isLocked(t0.plusMinutes(5))).isTrue();

        // After 16 minutes lock expired: 1 single wrong attempt resets counter to 1 (NOT locked!)
        LocalDateTime afterExpiry = t0.plusMinutes(16);
        assertThat(user.isLocked(afterExpiry)).isFalse();
        user.recordFailedLogin(afterExpiry, 5, 15);
        assertThat(user.getFailedLoginAttempts()).isEqualTo(1);
        assertThat(user.isLocked(afterExpiry)).isFalse();
    }

    @Test
    @DisplayName("P1 #8 & #9: Eszamanli refresh yarisi tek kazanana izin verir; logout ile iptal edilen eski refresh yeni oturumu kapatmaz")
    void concurrentRefreshAndLogoutRevokedTokenBehavior() throws Exception {
        userService.createAccountWithRole("ref_safe", "Ref", "Safe", "rs@org.test", "StrongPass1!", RoleName.USER);

        // Session 1 -> logout revokes rt1 (replacedById == null)
        MvcResult s1 = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "ref_safe", "password", "StrongPass1!"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode s1Json = objectMapper.readTree(s1.getResponse().getContentAsString());
        String access1 = s1Json.get("token").asText();
        String rt1 = s1Json.get("refreshToken").asText();

        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + access1))
                .andExpect(status().isNoContent());

        // Session 2 -> fresh login
        MvcResult s2 = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "ref_safe", "password", "StrongPass1!"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode s2Json = objectMapper.readTree(s2.getResponse().getContentAsString());
        String access2 = s2Json.get("token").asText();
        String rt2 = s2Json.get("refreshToken").asText();

        // P1 #9: Sending old logged-out rt1 fails 401, but Session 2 access2 MUST stay valid!
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", rt1))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + access2))
                .andExpect(status().isOk());

        // P1 #8: Concurrent refresh with the SAME rt2 -> at most 1 succeeds!
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> task = () -> mockMvc.perform(post("/api/auth/refresh")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("refreshToken", rt2))))
                    .andReturn().getResponse().getStatus();
            Future<Integer> f1 = pool.submit(task);
            Future<Integer> f2 = pool.submit(task);
            List<Integer> codes = List.of(f1.get(), f2.get());
            long successes = codes.stream().filter(c -> c == 200).count();
            assertThat(successes).isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("P1 #10 & #11: Rollback olan transaction hayalet SUCCESS audit kaydi birakmaz")
    void rolledBackTransactionDoesNotPersistSuccessAudit() {
        long before = auditEventRepository.count();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            auditService.record(
                    AuditEventType.DELEGATION_GRANTED, "SUCCESS",
                    "tx_actor", "tx_target", "Must roll back", Map.of(), null);
            throw new RuntimeException("Simulated DB failure after audit");
        })).isInstanceOf(RuntimeException.class);

        assertThat(auditEventRepository.count()).isEqualTo(before);
    }

    @Test
    @DisplayName("P1 #12: Outbox ayni aggregate icin basarisiz CREATE bitmeden sonraki REVOKE'u islemez")
    void outboxPreservesStrictPerAggregateOrderAcrossFailures() {
        String aggId = "del-order-" + UUID.randomUUID();
        Instant t0 = Instant.now(clock).minusSeconds(10);

        // Save CREATE first, REVOKE second for same delegation aggregate
        OutboxEventEntity createEv = outboxEventRepository.save(new OutboxEventEntity(
                "0001-create", "DELEGATION", aggId, OutboxService.EVENT_DELEGATION_CREATED,
                """
                {"delegationId":"%s","fromUserId":1,"fromUsername":"tl","fromFullName":"TL","fromRole":"TEAM_LEAD",
                 "toUserId":2,"toUsername":"po","toFullName":"PO","toRole":"PO",
                 "startDate":"2026-12-25T10:00:00","endDate":"2026-12-26T10:00:00","reason":"test","createdAt":"2026-12-25T10:00:00"}
                """.formatted(aggId),
                t0
        ));
        OutboxEventEntity revokeEv = outboxEventRepository.save(new OutboxEventEntity(
                "0002-revoke", "DELEGATION", aggId, OutboxService.EVENT_DELEGATION_REVOKED,
                """
                {"delegationId":"%s","revokedAt":"2026-12-25T11:00:00","revokeReason":"rev"}
                """.formatted(aggId),
                t0.plusSeconds(1)
        ));

        // Simulate Neo4j failure -> CREATE fails and enters retry backoff; REVOKE MUST remain untouched (retryCount=0)!
        graphGateway.setSimulateFailure(true);
        outboxProcessor.processPendingBatch(10);

        OutboxEventEntity createAfterFail = outboxEventRepository.findById(createEv.getId()).orElseThrow();
        OutboxEventEntity revokeAfterFail = outboxEventRepository.findById(revokeEv.getId()).orElseThrow();
        assertThat(createAfterFail.getRetryCount()).isEqualTo(1);
        assertThat(revokeAfterFail.getStatus()).isEqualTo("PENDING");
        assertThat(revokeAfterFail.getRetryCount()).isZero();

        // Recover Neo4j & reset nextAttemptAt -> both drain in exact order (CREATE then REVOKE -> REVOKED in graph)
        graphGateway.setSimulateFailure(false);
        createAfterFail.resetForReplay(Instant.now(clock).minusSeconds(1));
        outboxEventRepository.save(createAfterFail);

        int processed = outboxProcessor.processPendingBatch(10);
        assertThat(processed).isEqualTo(2);
        assertThat(graphGateway.findDelegationById(aggId, LocalDateTime.now(clock)))
                .isPresent()
                .get()
                .extracting("storedStatus")
                .isEqualTo("REVOKED");
    }

    @Test
    @DisplayName("P1 #14 & P2 #15: Uzun kullanici adi, gecersiz karakter ve hatali query parametresi 400 doner (500 degil)")
    void inputValidationAndTypeMismatchReturn400Not500() throws Exception {
        UserEntity user = userService.createAccountWithRole("val_usr", "Val", "Usr", "val@org.test", "StrongPass1!", RoleName.USER);
        String token = jwtService.generateToken(user);

        // >64 char username on login -> 400 (not 500 from DB column overflow!)
        String longUsername = "a".repeat(80);
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", longUsername, "password", "StrongPass1!"))))
                .andExpect(status().isBadRequest());

        // Invalid username characters on register -> 400
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "bad user?&=name",
                                "firstName", "Bad",
                                "lastName", "User",
                                "email", "bad@org.test",
                                "password", "StrongPass1!"
                        ))))
                .andExpect(status().isBadRequest());

        // Type mismatch query param -> 400 (not 500)
        mockMvc.perform(get("/api/delegations/check")
                        .param("userId", "not-a-number")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("P2 #16: CSV export 100 satirdan fazlasini sayfalar ve =+-@\\t\\r formullerini etkisizlestirir")
    void auditCsvExportPaginatesBeyond100AndNeutralizesTabAndCr() throws Exception {
        UserEntity admin = userService.createAccountWithRole("csv_adm", "Csv", "Admin", "csv@org.test", "StrongPass1!", RoleName.ADMIN);
        String token = jwtService.generateToken(admin);

        // Insert 105 events including TAB and CR formula injection payloads
        for (int i = 0; i < 103; i++) {
            auditService.record(AuditEventType.USER_LOGIN, "SUCCESS", "csv_adm", "csv_adm", "Event #" + i, Map.of(), admin.getOrganizationId());
        }
        auditService.record(AuditEventType.USER_LOGIN, "SUCCESS", "csv_adm", "csv_adm", "\t=CMD|' /C calc'!A0", Map.of(), admin.getOrganizationId());
        auditService.record(AuditEventType.USER_LOGIN, "SUCCESS", "csv_adm", "csv_adm", "\r+SUM(A1:A2)", Map.of(), admin.getOrganizationId());

        MvcResult res = mockMvc.perform(get("/api/audit/export").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Export-Count"))
                .andReturn();

        int exportedCount = Integer.parseInt(res.getResponse().getHeader("X-Export-Count"));
        assertThat(exportedCount).isGreaterThanOrEqualTo(105);

        String csv = res.getResponse().getContentAsString();
        assertThat(csv).contains("\"'	=CMD|");
        assertThat(csv).contains("\"'\r+SUM(A1:A2)\"");
    }

    @Test
    @DisplayName("P2 #17, #18, #19, #21 & P3 #24: ADMIN iptali, rol degisiminde otomatik iptal, token temizligi, Neo4j budama ve vekil ekip olusturma")
    void adminRevokeAutoRevokeCleanupPruneAndRealDelegatedWorkflow() throws Exception {
        UserEntity admin = userService.createAccountWithRole("ops_adm", "Ops", "Admin", "oa@org.test", "StrongPass1!", RoleName.ADMIN);
        UserEntity tl = userService.createAccountWithRole("ops_tl", "Ops", "Lead", "otl@org.test", "StrongPass1!", RoleName.TEAM_LEAD);
        UserEntity po = userService.createAccountWithRole("ops_po", "Ops", "PO", "opo@org.test", "StrongPass1!", RoleName.PO);

        String adminToken = jwtService.generateToken(admin);
        String tlToken = jwtService.generateToken(tl);
        String poToken = jwtService.generateToken(po);

        // P2 #21: Admin provisions a new user cleanly
        mockMvc.perform(post("/api/admin/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "prov_po",
                                "firstName", "Prov",
                                "lastName", "PO",
                                "email", "provpo@org.test",
                                "password", "StrongPass1!",
                                "role", "PO"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("PO"));

        // P3 #24: Before delegation, PO cannot create an organization team (403)
        mockMvc.perform(post("/api/organizations/current/teams")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", "PAY", "name", "Payments"))))
                .andExpect(status().isForbidden());

        // Grant active delegation tl -> po
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        MvcResult granted = mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "toUserId", po.getId(),
                                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.minusMinutes(5)),
                                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(4)),
                                "reason", "Real workflow test"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String delId = objectMapper.readTree(granted.getResponse().getContentAsString()).get("delegationId").asText();

        // P3 #24: With active verified delegation, PO CAN create a real team in the organization (201)!
        outboxService.awaitIdle(java.time.Duration.ofSeconds(3));
        mockMvc.perform(post("/api/organizations/current/teams")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", "PAY", "name", "Payments"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("PAY"));

        // Item H: Seed a historical EXPIRED delegation for tl and verify role change does NOT overwrite it to REVOKED
        DelegationEntity expiredHistory = delegationJpaRepository.save(new DelegationEntity(
                UUID.randomUUID().toString(),
                tl.getOrganizationId(),
                tl.getId(),
                po.getId(),
                now.minusDays(5),
                now.minusDays(2),
                "Historical expired delegation",
                "APPROVED",
                now.minusDays(5)
        ));

        // P2 #17: Role change of grantor away from TEAM_LEAD automatically revokes active delegation
        mockMvc.perform(patch("/api/admin/users/" + tl.getId() + "/role")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("role", "USER", "reason", "Role change"))))
                .andExpect(status().isOk());

        // Restoring TEAM_LEAD role later must NOT resurrect the auto-revoked delegation!
        mockMvc.perform(patch("/api/admin/users/" + tl.getId() + "/role")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("role", "TEAM_LEAD", "reason", "Restore"))))
                .andExpect(status().isOk());

        assertThat(delegationJpaRepository.findById(delId).orElseThrow().getStatus()).isEqualTo("REVOKED");
        // Historical expired delegation MUST remain ACTIVE (effective EXPIRED), never overwritten as REVOKED!
        assertThat(delegationJpaRepository.findById(expiredHistory.getId()).orElseThrow().getStatus()).isEqualTo("ACTIVE");

        // P2 #17: Create another delegation and verify ADMIN can revoke it directly
        MvcResult granted2 = mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + jwtService.generateToken(userRepository.findById(tl.getId()).orElseThrow()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "toUserId", po.getId(),
                                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusMinutes(5)),
                                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(4)),
                                "reason", "Admin revoke test"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String delId2 = objectMapper.readTree(granted2.getResponse().getContentAsString()).get("delegationId").asText();

        mockMvc.perform(delete("/api/delegations/" + delId2).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.storedStatus").value("REVOKED"));

        // P2 #19: Inject an orphaned Neo4j edge and verify reconciliation prunes it!
        graphGateway.createDelegation(
                "orphan-edge-999",
                new GraphNode(tl.getId(), tl.getUsername(), tl.getFullName(), "TEAM_LEAD"),
                new GraphNode(po.getId(), po.getUsername(), po.getFullName(), "PO"),
                now.minusMinutes(5), now.plusHours(1), "Orphan", now
        );
        Map<String, Object> report = delegationService.reconcileNeo4jProjection("ops_adm");
        assertThat(((Number) report.get("prunedDelegations")).intValue()).isEqualTo(1);
        assertThat(graphGateway.findDelegationById("orphan-edge-999", now)).isEmpty();

        // P2 #18: New password reset invalidates old token + cleanup job purges expired tokens
        String reset1 = userService.createPasswordResetTokenForEmail("opo@org.test");
        String reset2 = userService.createPasswordResetTokenForEmail("opo@org.test");
        mockMvc.perform(post("/api/auth/password-reset/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("token", reset1, "newPassword", "NewPass999!"))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/auth/password-reset/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("token", reset2, "newPassword", "NewPass999!"))))
                .andExpect(status().isNoContent());

        // Seed expired refresh & reset tokens and verify TokenCleanupJob purges them
        Instant longAgo = Instant.now(clock).minus(5, ChronoUnit.DAYS);
        refreshTokenRepository.save(new RefreshTokenEntity(
                UUID.randomUUID().toString(), totpService.hashSecretToken("old-rt"), "fam-old", po.getId(), longAgo, longAgo));
        passwordResetTokenRepository.save(new PasswordResetTokenEntity(
                UUID.randomUUID().toString(), totpService.hashSecretToken("old-pr"), po.getId(), longAgo, longAgo));
        tokenCleanupJob.purgeExpiredTokens();
        assertThat(refreshTokenRepository.findByTokenHash(totpService.hashSecretToken("old-rt"))).isEmpty();
        assertThat(passwordResetTokenRepository.findByTokenHash(totpService.hashSecretToken("old-pr"))).isEmpty();
    }

    @Test
    @DisplayName("Madde C & D: Yanlis parola 400 doner (401 degil); TL A'nin vekili PO1, TL A'nin baska talebini onaylayamaz (SoD)")
    void wrongPasswordReturns400AndDeputyPoCannotApproveOwnGrantorsRequest() throws Exception {
        // Item C: Wrong password in change-password and mfa/disable MUST return 400 (not 401!)
        UserEntity usr = userService.createAccountWithRole("c_usr", "C", "User", "c@org.test", "StrongPass1!", RoleName.USER);
        String usrToken = jwtService.generateToken(usr);

        mockMvc.perform(post("/api/auth/change-password")
                        .header("Authorization", "Bearer " + usrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "WrongCurrent9!",
                                "newPassword", "NewStrongPass2!"
                        ))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/auth/mfa/disable")
                        .header("Authorization", "Bearer " + usrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "password", "WrongCurrent9!",
                                "totpCode", "123456"
                        ))))
                .andExpect(status().isBadRequest());

        // Item D: Deputy PO two-person SoD rule
        UserEntity tlA = userService.createAccountWithRole("sod_tla", "TL", "A", "tla@sod.test", "StrongPass1!", RoleName.TEAM_LEAD);
        UserEntity tlB = userService.createAccountWithRole("sod_tlb", "TL", "B", "tlb@sod.test", "StrongPass1!", RoleName.TEAM_LEAD);
        UserEntity po1 = userService.createAccountWithRole("sod_po1", "PO", "One", "po1@sod.test", "StrongPass1!", RoleName.PO);
        UserEntity po2 = userService.createAccountWithRole("sod_po2", "PO", "Two", "po2@sod.test", "StrongPass1!", RoleName.PO);

        String tlAToken = jwtService.generateToken(tlA);
        String tlBToken = jwtService.generateToken(tlB);
        String po1Token = jwtService.generateToken(po1);
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);

        // 1) TL A grants active delegation to PO1 (while approval_required=false)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "toUserId", po1.getId(),
                                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.minusMinutes(5)),
                                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(4)),
                                "reason", "TL A -> PO1 active"
                        ))))
                .andExpect(status().isCreated());
        outboxService.awaitIdle(java.time.Duration.ofSeconds(3));

        // 2) Turn on approval_required=true and have TL A request a delegation for PO2
        var defOrg = organizationService.getOrCreateDefaultOrganization();
        organizationService.updateSettings("system", defOrg.getId(), new UpdateOrganizationSettingsRequest(true, true, 90));

        MvcResult pendingRes = mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "toUserId", po2.getId(),
                                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusMinutes(10)),
                                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(3)),
                                "reason", "TL A -> PO2 pending"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String pendingId = objectMapper.readTree(pendingRes.getResponse().getContentAsString()).get("delegationId").asText();

        // 3) PO1's ONLY delegation comes from TL A -> PO1 MUST be blocked (403) from approving TL A's request!
        mockMvc.perform(post("/api/delegations/" + pendingId + "/approve")
                        .header("Authorization", "Bearer " + po1Token))
                .andExpect(status().isForbidden());

        // 4) Now TL B ALSO grants an approved delegation to PO1 -> PO1 has an independent grantor (TL B != TL A) -> CAN approve!
        organizationService.updateSettings("system", defOrg.getId(), new UpdateOrganizationSettingsRequest(true, false, 90));
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "toUserId", po1.getId(),
                                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.minusMinutes(5)),
                                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(4)),
                                "reason", "TL B -> PO1 independent"
                        ))))
                .andExpect(status().isCreated());
        outboxService.awaitIdle(java.time.Duration.ofSeconds(3));

        mockMvc.perform(post("/api/delegations/" + pendingId + "/approve")
                        .header("Authorization", "Bearer " + po1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("APPROVED"));
    }
}
