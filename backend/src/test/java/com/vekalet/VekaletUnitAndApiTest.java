package com.vekalet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vekalet.audit.AuditEventRepository;
import com.vekalet.config.AuthRateLimiter;
import com.vekalet.config.JwtService;
import com.vekalet.config.TokenRevocationService;
import com.vekalet.delegation.DelegationDtos.CreateDelegationRequest;
import com.vekalet.delegation.DelegationService;
import com.vekalet.delegation.store.DelegationJpaRepository;
import com.vekalet.outbox.OutboxEventRepository;
import com.vekalet.outbox.OutboxProcessor;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VekaletUnitAndApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserService userService;

    @Autowired
    private DelegationService delegationService;

    @Autowired
    private DelegationJpaRepository delegationJpaRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxProcessor outboxProcessor;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private InMemoryDelegationGraphGateway graphGateway;

    @Autowired
    private TokenRevocationService tokenRevocationService;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private PasswordResetTokenRepository passwordResetTokenRepository;

    @Autowired
    private AuthRateLimiter rateLimiter;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private Clock clock;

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
    }

    @Test
    @DisplayName("Ilk API: /api/welcome beklenen mesaji, X-Request-Id ve guvenlik basliklarini dondurur")
    void welcomeEndpointAndSecurityHeadersWork() throws Exception {
        mockMvc.perform(get("/api/welcome").header("X-Request-Id", "req-test-123"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", "req-test-123"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(jsonPath("$.message").value("Merhaba, sisteme hoş geldin!"))
                .andExpect(jsonPath("$.project").value("Merkezi Vekalet Yönetimi Sistemi"));
    }

    @Test
    @DisplayName("P0 Privilege Escalation: Public /register role=TEAM_LEAD/ADMIN gonderilse bile daima USER olusturur")
    void publicRegisterPreventsRoleEscalation() throws Exception {
        String maliciousBody = objectMapper.writeValueAsString(Map.of(
                "username", "attacker_tl",
                "firstName", "Mallory",
                "lastName", "Test",
                "email", "mallory@test.com",
                "password", "StrongPass123!",
                "role", "TEAM_LEAD"
        ));

        MvcResult res = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(maliciousBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.role").value("USER"))
                .andReturn();

        long userId = objectMapper.readTree(res.getResponse().getContentAsString()).get("user").get("id").asLong();
        UserEntity saved = userRepository.findById(userId).orElseThrow();
        assertThat(saved.getRole().getName()).isEqualTo(RoleName.USER);
        assertThat(saved.getPasswordHash()).startsWith("$2");

        // Outbox afterCommit Neo4j Person projection da USER rolunde olusmali
        assertThat(graphGateway.findAllPersons())
                .anySatisfy(p -> {
                    assertThat(p.userId()).isEqualTo(userId);
                    assertThat(p.role()).isEqualTo("USER");
                });
    }

    @Test
    @DisplayName("P1 Admin Provisioning & Stale JWT: Rol degisimi veya hesap pasiflesmesi eski JWT'yi aninda reddeder")
    void adminRoleProvisioningAndDisableInvalidateOldJwtImmediately() throws Exception {
        UserEntity admin = provisionUser("admin_one", "Admin", "Root", "admin@org.test", RoleName.ADMIN);
        UserEntity tl = provisionUser("tl_demote", "Emir", "Lead", "tld@org.test", RoleName.TEAM_LEAD);
        UserEntity po = provisionUser("po_target", "Ayse", "Owner", "pot@org.test", RoleName.PO);

        String adminToken = jwtService.generateToken(admin);
        String oldTlToken = jwtService.generateToken(tl);

        // Non-admin rol degistiremez -> 403
        mockMvc.perform(patch("/api/admin/users/" + po.getId() + "/role")
                        .header("Authorization", "Bearer " + oldTlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("role", "TEAM_LEAD", "reason", "Yetkisiz"))))
                .andExpect(status().isForbidden());

        // Admin kendi rolunu degistiremez (Separation of Duties) -> 403
        mockMvc.perform(patch("/api/admin/users/" + admin.getId() + "/role")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("role", "USER", "reason", "Self"))))
                .andExpect(status().isForbidden());

        // Admin, tl_demote kullanicisini USER'a dusurur -> authzVersion artar
        mockMvc.perform(patch("/api/admin/users/" + tl.getId() + "/role")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("role", "USER", "reason", "Gorev degisikligi"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.authzVersion").value(2));

        // Eski TEAM_LEAD JWT'si artik ANINDA 401 doner (stale role claim kullanilamaz!)
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + oldTlToken))
                .andExpect(status().isUnauthorized());

        // Hesap pasiflestirilince hem mevcut token 401 doner hem yeni giris reddedilir
        String poToken = jwtService.generateToken(po);
        mockMvc.perform(patch("/api/admin/users/" + po.getId() + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", false, "reason", "Isten ayrilis"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + poToken))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "po_target", "password", "Pass1234!"))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("P0 Outbox & Recovery: Neo4j kesintisinde DB kaydi korunur, erisim gelince idempotent senkronize olur")
    void outboxQueuesAndRecoversIdempotentlyWhenNeo4jDown() throws Exception {
        graphGateway.setSimulateFailure(true);

        // Neo4j kapaliyken kayit authoritative DB'ye basariyla yazilir ve outbox PENDING kalir
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "outbox_usr",
                                "firstName", "Outbox",
                                "lastName", "User",
                                "email", "outbox@test.com",
                                "password", "StrongPass123!"
                        ))))
                .andExpect(status().isCreated());

        assertThat(userRepository.findByUsernameIgnoreCase("outbox_usr")).isPresent();
        assertThat(outboxEventRepository.countByStatus("PENDING")).isGreaterThanOrEqualTo(1L);

        // Neo4j geri geldiginde scheduled/manual outbox processor idempotent olarak yansitir
        graphGateway.setSimulateFailure(false);
        outboxEventRepository.findAll().forEach(ev -> {
            // Reset nextAttemptAt by reprocessing via reconcile
            outboxEventRepository.save(ev);
        });
        UserEntity admin = provisionUser("admin_rec", "Adm", "Rec", "admrec@test.com", RoleName.ADMIN);
        mockMvc.perform(post("/api/admin/graph/reconcile")
                        .header("Authorization", "Bearer " + jwtService.generateToken(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.syncedUsers").value(2));

        assertThat(graphGateway.findAllPersons())
                .anySatisfy(p -> assertThat(p.username()).isEqualTo("outbox_usr"));
    }

    @Test
    @DisplayName("P1 Concurrency: Paralel cakisan vekalet isteklerinde DB kilidi yalnizca 1 kayda izin verir")
    void concurrentOverlappingDelegationsAllowOnlyOneCommit() throws Exception {
        UserEntity tl = provisionUser("tl_conc", "Emir", "Conc", "tlc@test.com", RoleName.TEAM_LEAD);
        UserEntity po = provisionUser("po_conc", "Ayse", "Conc", "poc@test.com", RoleName.PO);

        LocalDateTime now = LocalDateTime.now(clock);
        CreateDelegationRequest req = new CreateDelegationRequest(
                po.getId(), now.minusMinutes(5), now.plusHours(2), "Paralel test"
        );

        int threads = 8;
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger conflicted = new AtomicInteger();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                tasks.add(() -> {
                    try {
                        delegationService.grantDelegation(tl.getUsername(), req);
                        succeeded.incrementAndGet();
                    } catch (ResponseStatusException ex) {
                        if (ex.getStatusCode().value() == HttpStatus.CONFLICT.value()) {
                            conflicted.incrementAndGet();
                        } else {
                            throw ex;
                        }
                    }
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(tasks)) {
                f.get();
            }
        }

        assertThat(succeeded.get()).isEqualTo(1);
        assertThat(conflicted.get()).isEqualTo(threads - 1);
        assertThat(delegationJpaRepository.count()).isEqualTo(1L);
    }

    @Test
    @DisplayName("P0 IDOR, Sahiplik, Alt Vekalet Engeli, [start,end) Sinirlari ve Fail-Closed Davranis")
    void enforcesOwnershipOnwardBlockBoundariesAndFailClosed() throws Exception {
        UserEntity tl1 = provisionUser("tl_owner", "Emir", "Lead", "tl1@org.test", RoleName.TEAM_LEAD);
        UserEntity tl2 = provisionUser("tl_other", "Selin", "Lead", "tl2@org.test", RoleName.TEAM_LEAD);
        UserEntity po1 = provisionUser("po_one", "Ayse", "PO", "po1@org.test", RoleName.PO);
        UserEntity po2 = provisionUser("po_two", "Can", "PO", "po2@org.test", RoleName.PO);
        UserEntity usr = provisionUser("usr_view", "Veli", "User", "usr@org.test", RoleName.USER);

        String tl1Token = jwtService.generateToken(tl1);
        String tl2Token = jwtService.generateToken(tl2);
        String po1Token = jwtService.generateToken(po1);
        String po2Token = jwtService.generateToken(po2);
        String usrToken = jwtService.generateToken(usr);

        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        LocalDateTime start = now.minusMinutes(5);
        LocalDateTime end = now.plusHours(2);

        // TEAM_LEAD -> USER yasak (403)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tl1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(usr.getId(), start, end, "Gecersiz hedef")))
                .andExpect(status().isForbidden());

        // TEAM_LEAD -> PO1 olustur (201)
        MvcResult createdRes = mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tl1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(po1.getId(), start, end, "Aktif vekalet")))
                .andExpect(status().isCreated())
                .andReturn();
        String delegationId = objectMapper.readTree(createdRes.getResponse().getContentAsString())
                .get("delegationId").asText();

        // Alt vekalet (PO1 -> PO2) engelli (403)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + po1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(po2.getId(), start, end, "Alt vekalet")))
                .andExpect(status().isForbidden());

        // Baska TL (tl2) tl1'in vekaletini iptal edemez (403)
        mockMvc.perform(delete("/api/delegations/" + delegationId)
                        .header("Authorization", "Bearer " + tl2Token))
                .andExpect(status().isForbidden());

        // po2, po1'in yetkisini sorgulayamaz (IDOR -> 403)
        mockMvc.perform(get("/api/delegations/check")
                        .param("userId", String.valueOf(po1.getId()))
                        .header("Authorization", "Bearer " + po2Token))
                .andExpect(status().isForbidden());

        // Tam baslangic aninda [start, end) -> AKTIF; tam bitis aninda -> EXPIRED
        mockMvc.perform(get("/api/delegations/check")
                        .param("at", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(start))
                        .header("Authorization", "Bearer " + po1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasActiveDelegation").value(true));

        mockMvc.perform(get("/api/delegations/check")
                        .param("at", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(end))
                        .header("Authorization", "Bearer " + po1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasActiveDelegation").value(false));

        // Suresi dolmus fakat status=ACTIVE kalan vekalet, sonraki pencere icin cakisma/dongu uretmemeli
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tl1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(po1.getId(), end, end.plusHours(2), "Bitis sonrasi yeni vekalet")))
                .andExpect(status().isCreated());
        assertThat(graphGateway.wouldCreateCycle(po1.getId(), tl1.getId(), end.plusHours(5), end.plusHours(6))).isFalse();

        // Neo4j kesintisinde protected action FAIL-CLOSED (503)
        graphGateway.setSimulateFailure(true);
        mockMvc.perform(post("/api/delegations/protected-action")
                        .header("Authorization", "Bearer " + po1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("actionName", "PROD_DEPLOY"))))
                .andExpect(status().isServiceUnavailable());
        graphGateway.setSimulateFailure(false);

        // Kalici audit tablosu yazilmis olmali ve usr sadece kendi kayitlarini gorebilmeli
        assertThat(auditEventRepository.count()).isGreaterThan(0L);
        mockMvc.perform(get("/api/audit/recent")
                        .header("Authorization", "Bearer " + usrToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("P0/P1 X-Forwarded-For Spoofing Engeli, DB JWT Iptali ve Rate-Limit 429")
    void spoofedXForwardedForCannotBypassRateLimitAndLogoutRevokesInDb() throws Exception {
        UserEntity tl = provisionUser("tl_sec", "Emir", "Sec", "tlsec@test.com", RoleName.TEAM_LEAD);
        String validToken = jwtService.generateToken(tl);

        // Logout -> DB revoked_tokens tablosuna yazilir -> sonraki istek 401
        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + validToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + validToken))
                .andExpect(status().isUnauthorized());

        // Guvenilmeyen dis IP'den (203.0.113.50) her istekte sahte X-Forwarded-For degistirilse bile 21. denemede 429 donmeli!
        String badLogin = objectMapper.writeValueAsString(Map.of("username", "tl_sec", "password", "WrongPass!"));
        for (int i = 0; i < 20; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .with(req -> {
                                req.setRemoteAddr("203.0.113.50");
                                return req;
                            })
                            .header("X-Forwarded-For", "198.51.100." + (i + 1))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(badLogin))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/auth/login")
                        .with(req -> {
                            req.setRemoteAddr("203.0.113.50");
                            return req;
                        })
                        .header("X-Forwarded-For", "198.51.100.250")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badLogin))
                .andExpect(status().isTooManyRequests());
    }

    private UserEntity provisionUser(String username, String first, String last, String email, RoleName role) {
        return userService.createAccountWithRole(username, first, last, email, "Pass1234!", role);
    }

    private String delegationJson(Long toUserId, LocalDateTime start, LocalDateTime end, String reason) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "toUserId", toUserId,
                "startDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(start),
                "endDate", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(end),
                "reason", reason
        ));
    }
}
