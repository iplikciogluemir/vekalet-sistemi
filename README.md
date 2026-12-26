# Merkezi Vekalet Yönetimi Sistemi

[![CI](https://github.com/iplikciogluemir/vekalet-sistemi/actions/workflows/ci.yml/badge.svg)](https://github.com/iplikciogluemir/vekalet-sistemi/actions/workflows/ci.yml)
![Java 25](https://img.shields.io/badge/Java-25%20LTS-orange?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17%20%2B%20Flyway-336791?logo=postgresql&logoColor=white)
![Neo4j](https://img.shields.io/badge/Neo4j-5%20Graph%20DB-008CC1?logo=neo4j&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-7.4%20Rate%20Limit-DC382D?logo=redis&logoColor=white)
![Angular](https://img.shields.io/badge/Angular-20-DD0031?logo=angular&logoColor=white)
![ELK Stack](https://img.shields.io/badge/ELK-TLS%208.17-005571?logo=elastic&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

Kurumsal organizasyon ve ekip hiyerarşisinde (`ADMIN`, `TEAM_LEAD`, `PO`, `USER`) yetkilerin **geçici, süreli, onay akışlı ve denetlenebilir** biçimde devredilmesini sağlayan **Java 25 (LTS)**, **Spring Boot 3.5**, **PostgreSQL 17 + Flyway**, **Neo4j 5 Graph Database**, **Redis 7**, **ELK Stack (TLS)** ve **Angular 20** tabanlı kurumsal vekalet yönetim platformu.

---

## Mimari Tasarım ve Neden Neo4j?

- **Otoritatif İşlem Kaynağı (PostgreSQL 17 / H2 Dev + Flyway V1–V3):** Tüm kimlik, rol, organizasyon, ekip, vekalet durumu, onay iş akışı, refresh/reset/revoked token ve denetim kayıtlarının tek doğruluk kaynağı (**Source of Truth**) ilişkisel veritabanıdır. `spring.jpa.hibernate.ddl-auto=validate` ile şema yalnızca versiyonlu Flyway göçleriyle yönetilir.
- **Transactional Outbox + Neo4j 5 Graph Projeksiyonu:** Kullanıcı ve onaylanmış vekalet değişiklikleri, ilişkisel DB işlemiyle **aynı ACID transaction içinde** `outbox_events` tablosuna yazılır. Çoklu-worker destekli `OutboxProcessor` (`FOR UPDATE SKIP LOCKED` + aggregate bazlı sıra garantisi + kısa lease transaction) değişiklikleri **Neo4j 5** grafına (`(:Person)-[:DELEGATED_TO]->(:Person)`) asenkron ve idempotent olarak yansıtır.
  - *Neden Neo4j?* Yetki zinciri analizi, döngü tespiti (`DELEGATED_TO*1..3`) ve canlı graf topolojisi görselleştirmesi için kullanılır; kritik yetki kontrollerinde Neo4j sonucu her zaman ilişkisel veritabanındaki güncel rol/organizasyon/onay durumuyla çapraz doğrulanır (**fail-closed**). Yetim veya onaysız Neo4j kenarları `/api/admin/graph/reconcile` ile budanır.
- **Gerçek Vekalet İş Akışları:** Aktif ve doğrulanmış `TEAM_LEAD` vekaletine sahip bir `PO` (Vekil Team Lead), yalnızca simülasyon endpoint'ini (`/api/delegations/protected-action`) değil; organizasyonunda **yeni ekip oluşturma** (`POST /api/organizations/current/teams`) ve **başka ekip arkadaşlarının bekleyen vekalet taleplerini onaylama/reddetme** (Separation of Duties korunarak) gibi gerçek iş akışlarını da yürütebilir.

---

## Öne Çıkan Kurumsal Yetenekler

- **Sertleştirilmiş Kimlik & Oturum Yönetimi:** Public `/api/auth/register` asla ayrıcalıklı rol kabul etmez (sunucu sabit `USER` atar; prod'da `PUBLIC_REGISTRATION_ENABLED=false` ile kapatılabilir ve `POST /api/admin/users` ile admin provisioning yapılır). İlk kurumsal `ADMIN`, prod'da ortam değişkenlerinden (`BOOTSTRAP_ADMIN_*`) tek seferlik ve idempotent olarak oluşturulur.
- **Refresh Token Rotasyonu & Eşzamanlılık Koruması:** `PESSIMISTIC_WRITE` + `@Version` kilidi ile eşzamanlı refresh yarışları engellenir; yalnızca rotasyonla değiştirilmiş (`replacedById != null`) token'ların tekrarı hırsızlık sayılır ve token ailesini iptal eder. Logout/şifre değişikliğiyle iptal edilen eski token'lar yeni geçerli oturumları kapatmaz.
- **Sertleştirilmiş TOTP MFA:** Secret'lar veritabanında **AES-256-GCM** (`MFA_ENCRYPTION_KEY`) ile şifreli saklanır, kurulum aşaması aktif MFA'yı etkilemeyen ayrı pending kolonlarda tutulur, aynı 30 sn penceresinde TOTP replay engellenir ve 12 karakterli kurtarma kodları **BCrypt** ile saklanır.
- **Gerçek SMTP Şifre Sıfırlama:** `MAIL_ENABLED=true` ve SMTP ayarları sağlandığında gerçek sıfırlama bağlantısı e-posta ile iletilir; SMTP yapılandırılmamışsa endpoint sahte başarı dönmek yerine dürüstçe `503 Service Unavailable` döner.
- **Dağıtık Hız Sınırlama & Güvenilir Proxy:** Redis 7 üzerinde atomik Lua (`INCR + EXPIRE`) rate limiter + CIDR tabanlı `ClientIpResolver` (spoofed `X-Forwarded-For` engelli).
- **Tek Bağlantılı Denetim & KVKK Uyumlu CSV Export:** `AuditService` ana transaction ile tek DB bağlantısını paylaşır (pool deadlock ve geri alınan işlemlerde hayalet `SUCCESS` audit riskini ortadan kaldırır), ELK JSON logunu `afterCommit` anında gönderir; CSV export sayfalıdır (10.000 satıra kadar) ve `=+-@\t\r` formül enjeksiyonuna karşı korumalıdır.
- **Sertleştirilmiş Production ELK (TLS + Auth):** `docker-compose.prod.yml` otomatik CA + düğüm sertifikası üretir (`elk-certs-init`), `kibana_system` ve en az ayrıcalıklı `logstash_writer` hesaplarını HTTPS üzerinden oluşturur (`elk-users-init`), tüm iç servis portlarını host'a kapalı tutar.

---

## Mimari Bakış

```mermaid
flowchart LR
    User["Kullanıcı / Tarayıcı"] --> FE["Angular 20 Dashboard\nNginx Non-Root (:4200)"]
    FE -->|/api/* + JWT| BE["Spring Boot 3.5 API\nJava 25 + Virtual Threads"]
    BE -->|ACID + Flyway V1-V3| PG[("PostgreSQL 17 Prod / H2 Dev\nAuthoritative Store + Outbox")]
    BE -->|Atomic Lua Rate Limit| RD[("Redis 7.4\n[internal]")]
    BE -->|Outbox Projection & Cypher| NEO[("Neo4j 5 Graph DB\n[internal]")]
    BE -.->|AfterCommit JSON\nTCP :5050| LS["Logstash"]
    LS -->|HTTPS + logstash_writer| ES[("Elasticsearch 8 TLS\nvekalet-logs-*")]
    ES --> KB["Kibana\nVekalet Takip Paneli"]
```

Detaylı dokümantasyon seti:
- [Mimari ve Veri Akışı](docs/ARCHITECTURE.md) · [Veritabanı & Outbox](docs/DATABASE.md) · [API Referansı](docs/API.md)
- [Güvenlik Mimarisi](docs/SECURITY.md) · [Tehdit Modeli (STRIDE)](docs/THREAT-MODEL.md) · [Test Stratejisi](docs/TESTING.md)
- [Dağıtım Rehberi](docs/DEPLOYMENT.md) · [Operasyon & Runbook](docs/OPERATIONS.md) · [Yedekleme & Geri Yükleme](docs/BACKUP-RESTORE.md) · [Felaket Kurtarma](docs/DISASTER-RECOVERY.md)
- [Production Kontrol Listesi](docs/PRODUCTION-CHECKLIST.md) · [Değişiklik Günlüğü](docs/CHANGELOG.md) · [Katkıda Bulunma](docs/CONTRIBUTING.md)

---

## Hızlı Başlangıç (Lokal Geliştirme — Docker Compose)

> Tüm lokal geliştirme portları güvenlik gereği yalnızca `127.0.0.1` arayüzüne bağlanır.

```bash
docker compose up -d --build
```

| Bileşen | Adres | Açıklama |
|---|---|---|
| **Angular Dashboard** | http://127.0.0.1:4200 | Ana yönetim arayüzü |
| **İlk API (Welcome)** | http://127.0.0.1:8080/api/welcome | `"Merhaba, sisteme hoş geldin!"` |
| **Swagger / OpenAPI** | http://127.0.0.1:8080/swagger-ui.html | İnteraktif API dokümantasyonu |
| **H2 Console** | http://127.0.0.1:8080/h2-console | JDBC: `jdbc:h2:mem:vekaletdb` · User: `sa` · Pass: *(boş)* |
| **Neo4j Browser** | http://127.0.0.1:7474 | User: `neo4j` · Pass: `vekalet123` *(lokal dev)* |
| **Kibana Vekalet Paneli** | http://127.0.0.1:5601/app/dashboards#/view/vekalet-takip | Canlı JSON denetim dashboard'u |

### Lokal Demo Hesapları *(Yalnızca Geliştirme — Prod'da Kapalıdır)*
Şifre: `Demo1234!` — `admin` (`ADMIN`), `tl` & `tl_selin` (`TEAM_LEAD`), `po` & `po_can` (`PO`), `user` (`USER`).

---

## Production Dağıtımı (PostgreSQL 17 + TLS ELK + Bootstrap ADMIN)

```bash
cp .env.example .env
# .env icindeki tum CHANGE_ME_* degerlerini `openssl rand -hex 32` ile degistirin
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

Production profilinde (`SPRING_PROFILES_ACTIVE=prod`):
- H2 Console, Swagger UI, demo seed ve varsayılan public kayıt **kapalıdır**.
- `ProductionSecurityGuard`, zayıf/eksik `JWT_SECRET`, `MFA_ENCRYPTION_KEY`, H2 URL'si veya açık H2/demo ayarında açılışı durdurur (**fail-fast**).
- PostgreSQL, Redis, Neo4j, Elasticsearch (TLS), Logstash, Kibana ve Backend host'a **sıfır port** açar (`internal: true` ağı).

---

## Test ve Doğrulama

```bash
# 1. Backend birim, güvenlik, MFA, concurrency, outbox ve gerçek Neo4j Cypher testleri
NEO4J_IT=true mvn -B verify -f backend/pom.xml

# 2. Gerçek PostgreSQL 17 + Flyway V1-V3 + ddl-auto=validate testi
POSTGRES_IT=true SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5432/vekalet_it \
  SPRING_DATASOURCE_DRIVER_CLASS_NAME=org.postgresql.Driver \
  SPRING_DATASOURCE_USERNAME=vekalet SPRING_DATASOURCE_PASSWORD=<pass> \
  mvn -B test -f backend/pom.xml -Dtest=PostgresFlywayIntegrationTest

# 3. Gerçek Redis 7.4 dağıtık Lua rate limiter testi
REDIS_IT=true SPRING_DATA_REDIS_HOST=127.0.0.1 SPRING_DATA_REDIS_PORT=6379 \
  mvn -B test -f backend/pom.xml -Dtest=RedisRateLimiterIntegrationTest

# 4. Angular birim testleri ve production build
cd frontend && npm ci && npm test && npm run build
```

---

## Lisans

Bu proje [MIT Lisansı](LICENSE) ile lisanslanmıştır.
