package com.vekalet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

    @BeforeEach
    void setUp() {
        userRepository.deleteAll();
        graphGateway.clear();
    }

    @Test
    @DisplayName("Ilk API: /api/welcome beklenen hos geldin mesajini dondurur")
    void welcomeEndpointWorks() throws Exception {
        mockMvc.perform(get("/api/welcome"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Merhaba, sisteme hoş geldin!"))
                .andExpect(jsonPath("$.project").value("Merkezi Vekalet Yönetimi Sistemi"));
    }

    @Test
    @DisplayName("Kayit olan kullanici H2'ye BCrypt ile yazilir ve ayni ID ile Graph Person dugumu olusur")
    void registerCreatesH2UserAndMatchingGraphPersonNode() throws Exception {
        JsonNode registered = registerUser("tl_emir", "Emir", "Yilmaz", "emir@test.com", "Secret123!", "TEAM_LEAD");
        long userId = registered.get("user").get("id").asLong();

        UserEntity saved = userRepository.findById(userId).orElseThrow();
        assertThat(saved.getPasswordHash()).isNotEqualTo("Secret123!");
        assertThat(saved.getPasswordHash()).startsWith("$2");

        assertThat(graphGateway.findAllPersons())
                .anySatisfy(person -> {
                    assertThat(person.userId()).isEqualTo(userId);
                    assertThat(person.username()).isEqualTo("tl_emir");
                    assertThat(person.role()).isEqualTo("TEAM_LEAD");
                });
    }

    @Test
    @DisplayName("Rol kisitlari: Sadece TEAM_LEAD -> PO vekalet verebilir; diger kombinasyonlar reddedilir")
    void enforcesRoleConstraintsAndDateValidation() throws Exception {
        JsonNode tl = registerUser("tl1", "Ali", "Lead", "tl1@test.com", "Pass1234!", "TEAM_LEAD");
        JsonNode po = registerUser("po1", "Ayse", "Owner", "po1@test.com", "Pass1234!", "PO");
        JsonNode po2 = registerUser("po2", "Can", "Owner", "po2@test.com", "Pass1234!", "PO");
        JsonNode usr = registerUser("usr1", "Veli", "User", "usr1@test.com", "Pass1234!", "USER");

        String tlToken = tl.get("token").asText();
        String poToken = po.get("token").asText();
        String usrToken = usr.get("token").asText();

        LocalDateTime start = LocalDateTime.now().minusMinutes(10);
        LocalDateTime end = LocalDateTime.now().plusHours(4);

        // TEAM_LEAD -> USER yasak (403)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(usr.get("user").get("id").asLong(), start, end, "Gecersiz hedef")))
                .andExpect(status().isForbidden());

        // PO -> PO yasak (403)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(po2.get("user").get("id").asLong(), start, end, "PO veremez")))
                .andExpect(status().isForbidden());

        // USER -> PO yasak (403)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + usrToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(po.get("user").get("id").asLong(), start, end, "USER veremez")))
                .andExpect(status().isForbidden());

        // Gecersiz tarih araligi (end <= start) -> 400
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(po.get("user").get("id").asLong(), end, start, "Ters tarih")))
                .andExpect(status().isBadRequest());

        // TEAM_LEAD -> PO basarili (201)
        mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(po.get("user").get("id").asLong(), start, end, "Yillik izin")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fromUsername").value("tl1"))
                .andExpect(jsonPath("$.toUsername").value("po1"))
                .andExpect(jsonPath("$.effectiveStatus").value("ACTIVE"));
    }

    @Test
    @DisplayName("Dinamik yetki kontrolu, korumali islem onayi ve iptal (revoke) akisi uctan uca calisir")
    void dynamicAuthorityCheckProtectedActionAndRevokeFlow() throws Exception {
        JsonNode tl = registerUser("tl_core", "Emir", "Lead", "tlcore@test.com", "Pass1234!", "TEAM_LEAD");
        JsonNode po = registerUser("po_core", "Zeynep", "PO", "pocore@test.com", "Pass1234!", "PO");

        String tlToken = tl.get("token").asText();
        String poToken = po.get("token").asText();
        long poId = po.get("user").get("id").asLong();

        // 1) Vekalet yokken PO korumali islemi calistiramaz (403)
        mockMvc.perform(post("/api/delegations/protected-action")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "actionName", "PROD_RELEASE_APPROVAL",
                                "targetResource", "payments-api v2.4"
                        ))))
                .andExpect(status().isForbidden());

        // 2) TL, PO'ya aktif tarih araliginda vekalet verir
        LocalDateTime start = LocalDateTime.now().minusMinutes(5);
        LocalDateTime end = LocalDateTime.now().plusHours(2);
        MvcResult createdRes = mockMvc.perform(post("/api/delegations")
                        .header("Authorization", "Bearer " + tlToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(delegationJson(poId, start, end, "Release vekaleti")))
                .andExpect(status().isCreated())
                .andReturn();
        String delegationId = objectMapper.readTree(createdRes.getResponse().getContentAsString())
                .get("delegationId").asText();

        // 3) Dinamik yetki sorgusu: su an aktif = true
        mockMvc.perform(get("/api/delegations/check")
                        .param("userId", String.valueOf(poId))
                        .header("Authorization", "Bearer " + poToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasActiveDelegation").value(true))
                .andExpect(jsonPath("$.hasTeamLeadAuthority").value(true))
                .andExpect(jsonPath("$.authoritySource").value("DELEGATED_AUTHORITY"));

        // 4) Gelecekte (bitis tarihinden sonra) sorgulama: aktif = false
        String afterExpiry = DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(end.plusHours(1));
        mockMvc.perform(get("/api/delegations/check")
                        .param("userId", String.valueOf(poId))
                        .param("at", afterExpiry)
                        .header("Authorization", "Bearer " + poToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasActiveDelegation").value(false))
                .andExpect(jsonPath("$.authoritySource").value("NONE"));

        // 5) Aktif vekalet varken PO korumali islemi basariyla calistirir
        mockMvc.perform(post("/api/delegations/protected-action")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "actionName", "PROD_RELEASE_APPROVAL",
                                "targetResource", "payments-api v2.4"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(true))
                .andExpect(jsonPath("$.authoritySource").value("DELEGATED_AUTHORITY"));

        // 6) TL vekaleti iptal eder -> PO tekrar 403 alir
        mockMvc.perform(delete("/api/delegations/" + delegationId)
                        .header("Authorization", "Bearer " + tlToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.effectiveStatus").value("REVOKED"));

        mockMvc.perform(post("/api/delegations/protected-action")
                        .header("Authorization", "Bearer " + poToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "actionName", "PROD_RELEASE_APPROVAL",
                                "targetResource", "payments-api v2.4"
                        ))))
                .andExpect(status().isForbidden());

        // 7) Audit kayitlari olusmus olmali
        mockMvc.perform(get("/api/audit/recent")
                        .header("Authorization", "Bearer " + tlToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventType").exists());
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
