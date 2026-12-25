# Mimari, Veri Şemaları, Domain Kuralları ve Güvenlik Modeli

Bu doküman, **Merkezi Vekalet Yönetimi Sistemi**nin veri modellerini, vekalet domain kurallarını, H2–Neo4j tutarlılık stratejisini, tehdit modelini ve ELK gözlemlenebilirlik akışını detaylandırır.

---

## 1. Sistem Mimarisi (Ağ Ayrımı + Polyglot Persistence)

```mermaid
flowchart LR
    UI["Angular 20 Dashboard\nNginx Unprivileged (:4200 → :8080)\n[edge network]"] -->|REST + JWT Bearer| API["Spring Boot 3.5\nJava 25 LTS + Virtual Threads\n[edge + internal]"]
    API -->|JPA / JDBC| DB[("H2 Dev / PostgreSQL Prod\nusers & roles\n(Source of Truth: Kimlik & Rol)")]
    API -->|Bolt + Cypher\n[internal]| NEO[("Neo4j 5 Graph DB\n(:Person)-[:DELEGATED_TO]->(:Person)\n(Source of Truth: Vekalet Bağı)")]
    API -.->|Async Logback JSON\nTCP :5050 [internal]| LS["Logstash"]
    LS --> ES[("Elasticsearch\nvekalet-logs-*")]
    ES --> KB["Kibana\nVekalet Takip Paneli"]
```

---

## 2. Domain Kuralları ve Karar Tablosu (Invariants)

| Kural | Politika | Zorlama Noktası |
|---|---|---|
| **Vekalet Yönü** | Yalnızca `TEAM_LEAD → PO` (doğrudan, **non-transitive**). | `DelegationRuleResult` + `DelegationService` |
| **Alt Vekalet (Onward Delegation)** | **Kapalı.** Aktif vekalete sahip bir `PO` başka bir kullanıcıya vekalet devredemez (yetki yükseltme koruması). | `DelegationRuleResult` (`GRANTOR_NOT_TEAM_LEAD`) |
| **Döngü (Cycle) Koruması** | Kendine vekalet ve grafik döngüsü yazma anında engellenir. | `Neo4jDelegationGraphGateway.wouldCreateCycle` |
| **Çakışma (Overlap) Koruması** | Aynı `(from, to)` çifti için tarih aralığı çakışan aktif vekalet `409 Conflict` döner. | `hasActiveOverlappingDelegation` + çift bazlı kilit |
| **Zaman Sınırları** | **Yarı açık aralık `[startDate, endDate)`**, tüm sunucu değerlendirmeleri tek bir `Clock.systemUTC()` üzerinden yapılır. | `DelegationView.computeEffectiveStatus` + Cypher `startDate <= now AND endDate > now` |
| **Maksimum Süre** | Varsayılan en fazla `90 gün` (`DELEGATION_MAX_DURATION_DAYS`). | `DelegationRuleResult` |
| **Sahiplik (Ownership / IDOR)** | Bir vekaleti yalnızca onu oluşturan `TEAM_LEAD` iptal edebilir; `PO`/`USER` başka kullanıcıların vekaletini sorgulayamaz (`403`). | `DelegationService` + `UserController` + `AuditController` |
| **Fail-Closed & Rol Senkronu** | Neo4j erişilemezse yetki kontrolü `503` ile güvenli reddedilir. Vekalet veren kişi H2'de `TEAM_LEAD` rolünü kaybederse veya silinirse Neo4j bağı geçersiz sayılır. | `DelegationService.checkAuthority` |

---

## 3. Veritabanı Source-of-Truth Matrisi (H2/JPA ↔ Neo4j)

| Veri Alanı | Birincil Kaynak (Source of Truth) | Çapraz Veritabanı Davranışı |
|---|---|---|
| Kullanıcı Kimliği, Parola Hash (BCrypt), Aktif Rol | **H2 (Dev) / PostgreSQL (Prod)** | Yetki kontrolünde her zaman canlı doğrulama yapılır. |
| `(:Person)` Düğümü (`userId` = H2 `users.id`) | **Neo4j** (H2 kaydıyla senkron) | Kayıt sırasında Neo4j yazımı başarısız olursa `@Transactional` H2 kaydını rollback eder. |
| `[:DELEGATED_TO]` İlişkisi, Tarihler, Durum | **Neo4j** | Benzersizlik kısıtı (`person_user_id_unique`) ve indeksler `Neo4jSchemaInitializer` ile açılışta oluşturulur. |

### İlişkisel Şema (H2 / PostgreSQL)

```mermaid
erDiagram
    ROLES ||--o{ USERS : "has role"
    ROLES {
        BIGINT id PK
        VARCHAR name UK "TEAM_LEAD | PO | USER"
        VARCHAR description
    }
    USERS {
        BIGINT id PK "Neo4j Person.userId ile birebir ayni"
        VARCHAR username UK
        VARCHAR first_name
        VARCHAR last_name
        VARCHAR email UK
        VARCHAR password_hash "BCrypt"
        BIGINT role_id FK
        TIMESTAMP created_at
    }
```

### Graph Şema & Cypher (Neo4j 5)

```cypher
// Benzersizlik ve performans indeksleri (Neo4jSchemaInitializer)
CREATE CONSTRAINT person_user_id_unique IF NOT EXISTS FOR (p:Person) REQUIRE p.userId IS UNIQUE;
CREATE INDEX delegation_id_idx IF NOT EXISTS FOR ()-[d:DELEGATED_TO]-() ON (d.delegationId);

// Dinamik aktif yetki kontrolü: yarı açık [startDate, endDate) aralığı
MATCH (from:Person)-[d:DELEGATED_TO]->(to:Person {userId: $userId})
WHERE d.status = 'ACTIVE'
  AND d.startDate <= localdatetime($now)
  AND d.endDate > localdatetime($now)
RETURN d.delegationId, from.userId, from.username, toString(d.startDate), toString(d.endDate)
ORDER BY d.endDate ASC
LIMIT 50;
```

---

## 4. Tehdit Modeli ve Alınan Güvenlik Önlemleri

| Tehdit | Uygulanan Önlem |
|---|---|
| **IDOR / Başkasının Vekaletini Okuma veya İptal Etme** | Backend seviyesinde kaynak sahipliği kontrolü (`fromUserId == actor.id`, `userId == actor.id`), ihlallerde `403` + `AUTHORIZATION_DENIED` ELK kaydı. |
| **Yetki Yükseltme (Privilege Escalation / Onward Delegation)** | Yalnızca `TEAM_LEAD → PO` direkt kuralı; aktif vekaleti olan `PO` başka kullanıcıya vekalet devredemez; yetki kontrolünde H2'den canlı rol doğrulaması yapılır. |
| **Çalınmış veya Çıkış Yapılmış JWT Kullanımı** | Kısa ömürlü (`60 dk` dev / `30 dk` prod), `HS256` + `iss` + `jti` doğrulamalı JWT; `POST /api/auth/logout` ile sunucu tarafında anında `jti` iptali (`TokenRevocationService`). |
| **Kaba Kuvvet (Brute-Force) Giriş Denemeleri** | `/api/auth/login` ve `/api/auth/register` uçlarında kayan pencere hız sınırlayıcı (`AuthRateLimiter`, `429 Too Many Requests`). |
| **Altyapı Portlarının Dışa Açılması** | `docker-compose.yml` tüm portları `127.0.0.1` ile sınırlar; `docker-compose.prod.yml` Neo4j, Elasticsearch, Logstash, Kibana ve Backend portlarını dışa kapatır (`internal: true` ağı) ve Elasticsearch güvenliğini açar. |
| **Kayıtlarda Hassas Veri Sızıntısı** | Parolalar, JWT'ler ve gereksiz kişisel veriler (e-posta) audit loglarına yazılmaz; her istek `X-Request-Id` (`traceId`) ile izlenir. |
| **Cypher / SQL Enjeksiyonu & Clickjacking / XSS** | Tüm sorgular parametreli (`$param`); Nginx üzerinde `CSP`, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy` başlıkları aktif; konteynerler non-root kullanıcıyla çalışır. |
