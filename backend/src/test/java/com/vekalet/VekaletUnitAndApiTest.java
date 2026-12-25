package com.vekalet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vekalet.audit.AuditService;
import com.vekalet.config.AuthRateLimiter;
import com.vekalet.config.TokenRevocationService;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserRepository;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
    private InMemoryDelegationGraphGateway graphGateway;

    @Autowired
    private TokenRevocationService tokenRevocationService;

    @Autowired
    private AuthRateLimiter rateLimiter;

    @Autowired
    private AuditService auditService;

    @Autowired
    private Clock clock;

    @BeforeEach
    void setUp() {
        userRepository.deleteAll();
        graphGateway.clear();
        tokenRevocationService.clear();
        rateLimiter.reset();
        auditService.clear();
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
    @DisplayName("Kayit H2'ye BCrypt ile yazilir, Neo4j basarisizsa H2 rollback yapilir")
    void registerCreatesH2UserAndRollsBackWhenNeo4jFails() throws Exception {
        JsonNode registered = registerUser("tl_emir", "Emir", "Yilmaz", "emir@test.com", "Secret123!", "TEAM_LEAD");
        long userId = registered.get("user").get("id").asLong();

        UserEntity saved = userRepository.findById(userId).orElseThrow();
        assertThat(saved.getPasswordHash()).isNotEqualTo("Secret123!").startsWith("$2");
        assertThat(graphGateway.findAllPersons())
                .anySatisfy(person -> {
                    assertThat(person.userId()).isEqualTo(userId);
                    assertThat(person.username()).isEqualTo("tl_emir");
                });

        // Neo4j kesintisinde H2 kaydi geri alinmali (cross-database consistency)
        graphGateway.setSimulateFailure(true);
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "po_fail",
                                "firstName", "Fail",
                                "lastName", "User",
                                "email", "fail@test.com",
                                "password", "Secret123!",
                                "role", "PO"
                        ))))
                .andExpect(status().isServiceUnavailable());
        assertThat(userRepository.findByUsernameIgnoreCase("po_fail")).isEmpty();
    }

    @Test
    @DisplayName("Rol kisitlari, alt vekalet engeli, maksimum sure ve cakisan vekalet engeli")
    void enforcesRoleConstraintsOnwardBlockOverlapAndMaxDuration() throws Exception {
        JsonNode tl = registerUser("tl1", "Ali", "Lead", "tl1@test.com", "Pass1234!", "TEAM_LEAD");
        JsonNode po = registerUser("po1", "Ayse", "Owner", "po1@test.com", "Pass1234!", "PO");
        JsonNode po2 = registerUser("po2", "Can", "Owner", "po2@test.com", "Pass1234!", "PO");
        JsonNode usr = registerUser("usr1", "Veli", "User", "usr1@test.com", "Pass1234!", "USER");

        String tlToken = tl.get("token").asText();
        String poToken = po.get("token").asText();
        String usrToken = usr.get("token").asText();
        long poId = po.get("user").get("id").asLong();

        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime start = now.minusMinutes(10);
        LocalDateTime end = now.plusHours(4);

        // TEAM_LEAD -> USER yasak (403)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(usr.get("user").get("id").asLong(), start, end, "Gecersiz hedef")))
                .andExpect(status().isForbidden());

        // USER -> PO yasak (403)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + usrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(poId, start, end, "USER veremez")))
                .andExpect(status().isForbidden());

        // Ters tarih -> 400
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(poId, end, start, "Ters tarih")))
                .andExpect(status().isBadRequest());

        // 90 gunden uzun vekalet -> 400
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(poId, start, start.plusDays(120), "Asiri uzun")))
                .andExpect(status().isBadRequest());

        // TEAM_LEAD -> PO basarili (201)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(poId, start, end, "Yillik izin")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.effectiveStatus").value("ACTIVE"));

        // Cakisan ayni cift vekaleti -> 409 Conflict
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(poId, now, end.plusHours(2), "Cakisan vekalet")))
                .andExpect(status().isConflict());

        // Aktif vekalet alan PO baskasina alt vekalet (onward delegation) veremez -> 403
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(po2.get("user").get("id").asLong(), start, end, "Alt vekalet denemesi")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("P0 IDOR & Sahiplik: Kullanicilar baskasinin vekaletini goremez veya iptal edemez")
    void enforcesResourceLevelOwnershipAndPreventsIdor() throws Exception {
        JsonNode tl1 = registerUser("tl_owner", "Emir", "Lead", "tl1@org.test", "Pass1234!", "TEAM_LEAD");
        JsonNode tl2 = registerUser("tl_other", "Selin", "Lead", "tl2@org.test", "Pass1234!", "TEAM_LEAD");
        JsonNode po1 = registerUser("po_one", "Ayse", "PO", "po1@org.test", "Pass1234!", "PO");
        JsonNode po2 = registerUser("po_two", "Can", "PO", "po2@org.test", "Pass1234!", "PO");
        JsonNode usr = registerUser("usr_view", "Veli", "User", "usr@org.test", "Pass1234!", "USER");

        String tl1Token = tl1.get("token").asText();
        String tl2Token = tl2.get("token").asText();
        String po2Token = po2.get("token").asText();
        String usrToken = usr.get("token").asText();
        long po1Id = po1.get("user").get("id").asLong();

        LocalDateTime now = LocalDateTime.now(clock);
        MvcResult createdRes = mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tl1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(po1Id, now.minusMinutes(5), now.plusHours(2), "Sahiplik testi")))
                .andExpect(status().isCreated())
                .andReturn();
        String delegationId = objectMapper.readTree(createdRes.getResponse().getContentAsString())
                .get("delegationId").asText();

        // Baska TEAM_LEAD (tl2), tl1'in verdigi vekaleti iptal edemez (403)
        mockMvc.perform(delete("/api/delegations/" + delegationId)
                        .header("Authorization", "Bearer " + tl2Token))
                .andExpect(status().isForbidden());

        // po2, po1'in yetki durumunu ID degistirerek sorgulayamaz (403)
        mockMvc.perform(get("/api/delegations/check")
                        .param("userId", String.valueOf(po1Id))
                        .header("Authorization", "Bearer " + po2Token))
                .andExpect(status().isForbidden());

        // usr, baskasinin profilini okuyamaz (403) ve vekalet listesinde baskasinin kaydini gormez
        mockMvc.perform(get("/api/users/" + po1Id)
                        .header("Authorization", "Bearer " + usrToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/delegations")
                        .header("Authorization", "Bearer " + usrToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // Sadece asil sahip (tl1) iptal edebilir (200) ve ikinci iptal idempotenttir (200)
        mockMvc.perform(delete("/api/delegations/" + delegationId)
                        .header("Authorization", "Bearer " + tl1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.effectiveStatus").value("REVOKED"));

        mockMvc.perform(delete("/api/delegations/" + delegationId)
                        .header("Authorization", "Bearer " + tl1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.effectiveStatus").value("REVOKED"));
    }

    @Test
    @DisplayName("P0 Zaman sinirlari [start, end), fail-closed Neo4j kesintisi ve H2 rol tutarsizligi")
    void exactTimeBoundariesAndFailClosedBehavior() throws Exception {
        JsonNode tl = registerUser("tl_time", "Emir", "Lead", "tltime@test.com", "Pass1234!", "TEAM_LEAD");
        JsonNode po = registerUser("po_time", "Zeynep", "PO", "potime@test.com", "Pass1234!", "PO");

        String tlToken = tl.get("token").asText();
        String poToken = po.get("token").asText();
        long tlId = tl.get("user").get("id").asLong();
        long poId = po.get("user").get("id").asLong();

        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime start = now.plusHours(1);
        LocalDateTime end = now.plusHours(3);

        // Gelecekteki vekalet -> su an SCHEDULED, aktif yetki vermez
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(poId, start, end, "Gelecek planli vekalet")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.effectiveStatus").value("SCHEDULED"));

        // Baslangictan 1 saniye once -> aktif degil
        mockMvc.perform(get("/api/delegations/check")
                        .param("at", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(start.minusSeconds(1)))
                        .header("Authorization", "Bearer " + poToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasActiveDelegation").value(false));

        // Tam baslangic aninda [start, end) -> AKTIF
        mockMvc.perform(get("/api/delegations/check")
                        .param("at", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(start))
                        .header("Authorization", "Bearer " + poToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasActiveDelegation").value(true))
                .andExpect(jsonPath("$.authoritySource").value("DELEGATED_AUTHORITY"));

        // Tam bitis aninda [start, end) -> EXPIRED (aktif degil)
        mockMvc.perform(get("/api/delegations/check")
                        .param("at", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(end))
                        .header("Authorization", "Bearer " + poToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasActiveDelegation").value(false));

        // Neo4j kesintisinde korumali islem FAIL-CLOSED (503) donmeli
        graphGateway.setSimulateFailure(true);
        mockMvc.perform(post("/api/delegations/protected-action")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("actionName", "DEPLOY"))))
                .andExpect(status().isServiceUnavailable());
        graphGateway.setSimulateFailure(false);

        // Vekalet veren H2'den silinirse (cross-db tutarsizlik) Neo4j bagi gecersiz sayilir (fail-closed)
        userRepository.deleteById(tlId);
        mockMvc.perform(get("/api/delegations/check")
                        .param("at", DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(start.plusMinutes(5)))
                        .header("Authorization", "Bearer " + poToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasActiveDelegation").value(false))
                .andExpect(jsonPath("$.authoritySource").value("NONE"));
    }

    @Test
    @DisplayName("P1 JWT guvenligi: bozuk imza 401, logout sonrasi token iptali 401 ve login rate-limit 429")
    void jwtTamperingLogoutRevocationAndRateLimit() throws Exception {
        JsonNode tl = registerUser("tl_sec", "Emir", "Sec", "tlsec@test.com", "Pass1234!", "TEAM_LEAD");
        String validToken = tl.get("token").asText();

        // Bozulmus (tampered) JWT -> 401
        String tampered = validToken.substring(0, validToken.length() - 4) + "XXXX";
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + tampered))
                .andExpect(status().isUnauthorized());

        // Logout -> token sunucuda iptal edilir -> ayni token ile sonraki istek 401 doner
        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + validToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + validToken))
                .andExpect(status().isUnauthorized());

        // Asiri basarisiz login denemesi -> 429 Too Many Requests
        String badLogin = objectMapper.writeValueAsString(Map.of("username", "tl_sec", "password", "WrongPass!"));
        for (int i = 0; i < 20; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(badLogin))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badLogin))
                .andExpect(status().isTooManyRequests());
    }

    private JsonNode registerUser(
            String username, String firstName, String lastName, String email, String password, String role
    ) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "username", username,
                "firstName", firstName,
                "lastName", lastName,
                "email", email,
                "password", password,
                "role", role
        ));
        MvcResult result = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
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
