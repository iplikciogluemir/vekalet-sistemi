# Mimari, Veri Şemaları ve Mühendislik Kararları

Bu doküman, **Merkezi Vekalet Yönetimi Sistemi**nin veri modellerini, H2–Neo4j hibrit depolama tasarımını, Cypher sorgularını ve ELK gözlemlenebilirlik akışını detaylandırır.

---

## 1. Sistem Mimarisi (Polyglot Persistence + Observability)

```mermaid
flowchart LR
    UI["Angular 20 Dashboard\n(:4200)"] -->|REST + JWT Bearer| API["Spring Boot 3.5\nJava 25 LTS + Virtual Threads\n(:8080)"]
    API -->|JPA / JDBC| H2[("H2 In-Memory DB\nusers & roles")]
    API -->|Bolt + Cypher| NEO[("Neo4j 5 Graph DB\n(:Person)-[:DELEGATED_TO]->(:Person)")]
    API -.->|Async Logback JSON\nTCP :5050| LS["Logstash"]
    LS --> ES[("Elasticsearch\nvekalet-logs-*")]
    ES --> KB["Kibana\nVekalet Takip Paneli (:5601)"]
```

---

## 2. Veri Şemaları (Sözleşme 3. Adım: Şema Çizimi)

### 2.1 İlişkisel Şema — H2 Database (Kimlik & Rol)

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

### 2.2 Graph Şeması — Neo4j (Vekalet & Yetki Zinciri)

```mermaid
graph LR
    TL["(:Person)\nuserId: 1\nusername: tl\nfullName: Emir Yilmaz\nrole: TEAM_LEAD"]
    PO["(:Person)\nuserId: 3\nusername: po\nfullName: Ayse Demir\nrole: PO"]
    U["(:Person)\nuserId: 5\nusername: user\nfullName: Mehmet Aydin\nrole: USER"]

    TL -- "[:DELEGATED_TO]\ndelegationId: UUID\nstartDate: LocalDateTime\nendDate: LocalDateTime\nreason: String\nstatus: ACTIVE | REVOKED\ncreatedAt: LocalDateTime" --> PO
```

### Tutarlılık Garantisi (H2 ↔ Neo4j)
- Kullanıcı `POST /api/auth/register` ile kayıt olduğunda önce H2 `users` tablosuna BCrypt parolasıyla yazılır ve üretilen `id` alınır.
- Aynı `@Transactional` akışı içinde Neo4j'de `MERGE (p:Person {userId: $userId})` çalıştırılır.
- Neo4j düğümü oluşturulamazsa istisna fırlatılır ve H2 işlemi otomatik rollback edilerek iki veritabanının senkronizasyonu korunur.

---

## 3. Kritik Neo4j Cypher Sorguları

### 3.1 Dinamik Aktif Vekalet Kontrolü (4. Aşama)
"X kişisinin şu an tarih aralığında aktif bir vekaleti var mı?"

```cypher
MATCH (from:Person)-[d:DELEGATED_TO]->(to:Person {userId: $userId})
WHERE d.status = 'ACTIVE'
  AND d.startDate <= localdatetime($now)
  AND d.endDate >= localdatetime($now)
RETURN d.delegationId AS delegationId,
       from.userId AS fromUserId,
       from.username AS fromUsername,
       to.userId AS toUserId,
       toString(d.startDate) AS startDate,
       toString(d.endDate) AS endDate,
       d.reason AS reason,
       d.status AS status
ORDER BY d.endDate ASC
```

### 3.2 Değişken Uzunluklu Yetki Zinciri Sorgusu
Graph veritabanının gücünü kullanarak 1'den 5 halkaya kadar aktif vekalet yollarını tek sorguda çözümler:

```cypher
MATCH path = (origin:Person)-[rels:DELEGATED_TO*1..5]->(target:Person {userId: $userId})
WHERE ALL(r IN rels WHERE r.status = 'ACTIVE'
                      AND r.startDate <= localdatetime($now)
                      AND r.endDate >= localdatetime($now))
RETURN [n IN nodes(path) | n.username + ' (' + n.role + ')'] AS chain
ORDER BY length(path) ASC
```

---

## 4. Kullanılan Java 25 LTS Özellikleri

| Özellik | Kullanım Yeri | Katkısı |
|---|---|---|
| **Virtual Threads** (`spring.threads.virtual.enabled=true`) | `application.properties` | H2, Neo4j Bolt ve Logstash I/O işlemlerinde düşük maliyetli yüksek eşzamanlılık |
| **Sealed Interfaces & Pattern Matching (`switch`)** | `DelegationRuleResult.java`, `DelegationService.java` | Tüm vekalet kuralı sonuçlarının derleme zamanında eksiksiz (`exhaustive`) kontrolü |
| **Records** | `UserDtos.java`, `DelegationDtos.java`, `AuditEvent.java` | Değişmez (immutable), sıfır boilerplate veri taşıma modelleri |
| **Unnamed Variables (`_`)** | `Neo4jDelegationGraphGateway.java`, `DelegationService.java` | Kullanılmayan lambda/catch/pattern parametrelerinde temiz sözdizimi |
| **Text Blocks (`"""`)** | `Neo4jDelegationGraphGateway.java` | Okunabilir, çok satırlı Cypher sorguları |

---

## 5. ELK Stack İzlenebilirlik Akışı (5. Aşama)

Her kritik iş olayı `AuditService` üzerinden `LogstashMarkers.appendEntries(...)` ile yapılandırılmış JSON olarak `AsyncAppender` → `LogstashTcpSocketAppender` (TCP `:5050`) hattına gönderilir:

- `USER_REGISTERED`
- `USER_LOGIN` (`SUCCESS` / `FAILURE`)
- `DELEGATION_GRANTED`
- `DELEGATION_REJECTED` (rol kısıtı veya tarih hatası ihlallerinde)
- `DELEGATION_REVOKED`
- `AUTHORITY_CHECKED` (`AUTHORIZED` / `NO_ACTIVE_DELEGATION`)
- `PROTECTED_ACTION_EXECUTED` (`APPROVED` / `DENIED`)

Logstash (`elk/logstash/vekalet.conf`) gelen JSON satırlarını günlük indeksler halinde (`vekalet-logs-YYYY.MM.dd`) Elasticsearch'e yazar. `scripts/setup-kibana.py` ise Elasticsearch index template'ini ve hazır **"Vekalet Takip Paneli"** Kibana dashboard'unu (`elk/kibana/vekalet-takip-paneli.ndjson`) otomatik olarak içeri aktarır.
