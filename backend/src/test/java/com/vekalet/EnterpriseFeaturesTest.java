package com.vekalet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vekalet.audit.AuditEventRepository;
import com.vekalet.config.AuthRateLimiter;
import com.vekalet.config.JwtService;
import com.vekalet.config.TokenRevocationService;
import com.vekalet.config.TotpService;
import com.vekalet.delegation.store.DelegationJpaRepository;
import com.vekalet.organization.OrganizationDtos.CreateOrganizationRequest;
import com.vekalet.organization.OrganizationDtos.OrganizationSummary;
import com.vekalet.organization.OrganizationDtos.UpdateOrganizationSettingsRequest;
import com.vekalet.organization.OrganizationService;
import com.vekalet.outbox.OutboxEventRepository;
import com.vekalet.user.PasswordResetTokenRepository;
import com.vekalet.user.RefreshTokenRepository;
import com.vekalet.user.RoleName;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserRepository;
import com.vekalet.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EnterpriseFeaturesTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private UserService userService;
    @Autowired private OrganizationService organizationService;
    @Autowired private DelegationJpaRepository delegationJpaRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private AuditEventRepository auditEventRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private PasswordResetTokenRepository passwordResetTokenRepository;
    @Autowired private TokenRevocationService tokenRevocationService;
    @Autowired private InMemoryDelegationGraphGateway graphGateway;
    @Autowired private AuthRateLimiter rateLimiter;
    @Autowired private JwtService jwtService;
    @Autowired private TotpService totpService;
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
        // Reset default org settings
        var defOrg = organizationService.getOrCreateDefaultOrganization();
        organizationService.updateSettings("system", defOrg.getId(), new UpdateOrganizationSettingsRequest(true, false, 90));
    }

    @Test
    @DisplayName("Multi-Org Izolasyonu: Org A TEAM_LEAD, Org B kullanicilarina erisemez ve vekalet veremez")
    void enforcesStrictCrossOrganizationIsolation() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        OrganizationSummary orgA = organizationService.createOrganization(
                "admin", new CreateOrganizationRequest("ORGA_" + suffix, "Kurum A", false, 90));
        OrganizationSummary orgB = organizationService.createOrganization(
                "admin", new CreateOrganizationRequest("ORGB_" + suffix, "Kurum B", false, 90));

        UserEntity tlA = userService.createAccountInOrganization(
                "tla_" + suffix, "Lead", "A", "tla_" + suffix + "@a.test", "StrongPass1!",
                RoleName.TEAM_LEAD, orgA.id(), orgA.teams().getFirst().id());
        UserEntity poB = userService.createAccountInOrganization(
                "pob_" + suffix, "PO", "B", "pob_" + suffix + "@b.test", "StrongPass1!",
                RoleName.PO, orgB.id(), orgB.teams().getFirst().id());

        String tlAToken = jwtService.generateToken(tlA);

        // Org A TL, Org B PO profilini okuyamaz (403)
        mockMvc.perform(get("/api/users/" + poB.getId()).header("Authorization", "Bearer " + tlAToken))
                .andExpect(status().isForbidden());

        // Org A TL, Org B PO'ya vekalet veremez (403)
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "toUserId", poB.getId(),
                                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.minusMinutes(5)),
                                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(2)),
                                "reason", "Cross-org test"
                        ))))
                .andExpect(status().isForbidden());

        // Org A TL, Org B PO yetki sorgusu yapamaz (403)
        mockMvc.perform(get("/api/delegations/check")
                        .param("userId", String.valueOf(poB.getId()))
                        .header("Authorization", "Bearer " + tlAToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Onay Akisi (Approval Workflow) ve Separation of Duties (kendi talebini onaylayamaz)")
    void delegationApprovalWorkflowAndSeparationOfDuties() throws Exception {
        var defaultOrg = organizationService.getOrCreateDefaultOrganization();
        organizationService.updateSettings("admin", defaultOrg.getId(),
                new UpdateOrganizationSettingsRequest(true, true, 90));

        UserEntity tl1 = userService.createAccountWithRole("tl_req", "Req", "Lead", "tlr@org.test", "StrongPass1!", RoleName.TEAM_LEAD);
        UserEntity tl2 = userService.createAccountWithRole("tl_app", "App", "Lead", "tla@org.test", "StrongPass1!", RoleName.TEAM_LEAD);
        UserEntity po = userService.createAccountWithRole("po_app", "Target", "PO", "poa@org.test", "StrongPass1!", RoleName.PO);

        String tl1Token = jwtService.generateToken(tl1);
        String tl2Token = jwtService.generateToken(tl2);
        String poToken = jwtService.generateToken(po);

        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        MvcResult created = mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tl1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "toUserId", po.getId(),
                                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.minusMinutes(5)),
                                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(now.plusHours(2)),
                                "reason", "Onay gerektiren vekalet"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.approvalStatus").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.effectiveStatus").value("PENDING_APPROVAL"))
                .andReturn();
        String delId = objectMapper.readTree(created.getResponse().getContentAsString()).get("delegationId").asText();

        // Onaylanmadan once PO korumali islem yapamaz (403)
        mockMvc.perform(post("/api/delegations/protected-action")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("actionName", "DEPLOY"))))
                .andExpect(status().isForbidden());

        // Talep eden (tl1) kendi talebini onaylayamaz (SoD -> 403)
        mockMvc.perform(post("/api/delegations/" + delId + "/approve")
                        .header("Authorization", "Bearer " + tl1Token))
                .andExpect(status().isForbidden());

        // Ikinci TEAM_LEAD (tl2) onaylar -> Neo4j projection olusur -> PO artik 200 alir
        mockMvc.perform(post("/api/delegations/" + delId + "/approve")
                        .header("Authorization", "Bearer " + tl2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("APPROVED"))
                .andExpect(jsonPath("$.approverUsername").value("tl_app"));

        mockMvc.perform(post("/api/delegations/protected-action")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("actionName", "DEPLOY"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authoritySource").value("DELEGATED_AUTHORITY"));
    }

    @Test
    @DisplayName("Refresh Token Rotasyonu ve Reuse Detection (calinan token ailesi tamamen iptal edilir)")
    void refreshTokenRotationAndReuseDetection() throws Exception {
        userService.createAccountWithRole("ref_usr", "Ref", "User", "ref@org.test", "StrongPass1!", RoleName.USER);

        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "ref_usr", "password", "StrongPass1!"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode loginJson = objectMapper.readTree(loginRes.getResponse().getContentAsString());
        String rt1 = loginJson.get("refreshToken").asText();

        // Ilk rotasyon basarili -> rt2 uretilir
        MvcResult rotRes = mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", rt1))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode rotJson = objectMapper.readTree(rotRes.getResponse().getContentAsString());
        String rt2 = rotJson.get("refreshToken").asText();
        String access2 = rotJson.get("token").asText();

        // Eski rt1 tekrar kullanilirsa (token theft) -> 401 + tum aile ve access2 iptal edilir!
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", rt1))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", rt2))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + access2))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("TOTP MFA Kurulumu, Giris Dogrulamasi, Tek Kullanimlik Kurtarma Kodu ve Admin MFA Reset")
    void totpMfaEnrollmentLoginRecoveryAndAdminReset() throws Exception {
        UserEntity admin = userService.createAccountWithRole("mfa_adm", "Adm", "MFA", "mfaadm@org.test", "StrongPass1!", RoleName.ADMIN);
        UserEntity usr = userService.createAccountWithRole("mfa_usr", "Usr", "MFA", "mfausr@org.test", "StrongPass1!", RoleName.USER);

        String usrToken = jwtService.generateToken(usr);
        MvcResult setupRes = mockMvc.perform(post("/api/auth/mfa/setup")
                        .header("Authorization", "Bearer " + usrToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode setup = objectMapper.readTree(setupRes.getResponse().getContentAsString());
        String secret = setup.get("secret").asText();
        String recoveryCode = setup.get("recoveryCodes").get(0).asText();

        // Canli TOTP kodu ile MFA etkinlestir
        String liveCode = totpService.currentCode(secret);
        mockMvc.perform(post("/api/auth/mfa/enable")
                        .header("Authorization", "Bearer " + usrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("totpCode", liveCode))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnabled").value(true));

        // MFA kodu olmadan giris -> 401
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "mfa_usr", "password", "StrongPass1!"))))
                .andExpect(status().isUnauthorized());

        // Ayni 30sn penceresindeki TOTP kodunun tekrari (replay) reddedilir -> 401
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "mfa_usr", "password", "StrongPass1!", "totpCode", liveCode))))
                .andExpect(status().isUnauthorized());

        // Kurtarma kodu (12 karakter, BCrypt hash'li) 1 kez calisir, 2. kez reddedilir
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "mfa_usr", "password", "StrongPass1!", "totpCode", recoveryCode))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "mfa_usr", "password", "StrongPass1!", "totpCode", recoveryCode))))
                .andExpect(status().isUnauthorized());

        // Admin MFA reset -> MFA kapanir
        mockMvc.perform(post("/api/admin/users/" + usr.getId() + "/mfa-reset")
                        .header("Authorization", "Bearer " + jwtService.generateToken(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnabled").value(false));
    }

    @Test
    @DisplayName("Hesap Kilitleme (Lockout), Sifre Sifirlama ve Audit CSV Export")
    void accountLockoutPasswordResetAndAuditCsvExport() throws Exception {
        UserEntity tl = userService.createAccountWithRole("lock_tl", "Lock", "Lead", "locktl@org.test", "StrongPass1!", RoleName.TEAM_LEAD);

        // 5 hatali sifre -> hesap kilitlenir -> 6. denemede DOGRU sifre bile 401 doner
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("username", "lock_tl", "password", "WrongPass9!"))))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "lock_tl", "password", "StrongPass1!"))))
                .andExpect(status().isUnauthorized());

        // Tek kullanimlik sifre sifirlama kilidi kaldirir ve yeni sifreyle giris saglar
        String resetToken = userService.createPasswordResetTokenForEmail("locktl@org.test");
        assertThat(resetToken).isNotBlank();

        mockMvc.perform(post("/api/auth/password-reset/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("token", resetToken, "newPassword", "NewStrongPass2!"))))
                .andExpect(status().isNoContent());

        // Ayni reset token tekrar kullanilamaz (400)
        mockMvc.perform(post("/api/auth/password-reset/confirm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("token", resetToken, "newPassword", "AnotherPass3!"))))
                .andExpect(status().isBadRequest());

        // Yeni sifreyle giris ve Audit CSV Export (TEAM_LEAD -> 200 text/csv)
        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "lock_tl", "password", "NewStrongPass2!"))))
                .andExpect(status().isOk())
                .andReturn();
        String newToken = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("token").asText();

        mockMvc.perform(get("/api/audit/export").header("Authorization", "Bearer " + newToken))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"));
    }
}
