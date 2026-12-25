# Merkezi Vekalet Yönetimi Sistemi

[![CI](https://github.com/iplikciogluemir/vekalet-sistemi/actions/workflows/ci.yml/badge.svg)](https://github.com/iplikciogluemir/vekalet-sistemi/actions/workflows/ci.yml)
![Java 25](https://img.shields.io/badge/Java-25%20LTS-orange?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white)
![Neo4j](https://img.shields.io/badge/Neo4j-5%20Graph%20DB-008CC1?logo=neo4j&logoColor=white)
![Angular](https://img.shields.io/badge/Angular-20-DD0031?logo=angular&logoColor=white)
![ELK Stack](https://img.shields.io/badge/ELK-Elasticsearch%20%7C%20Logstash%20%7C%20Kibana-005571?logo=elastic&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

Kurumsal bir hiyerarşide (`TEAM_LEAD`, `PO`, `USER`) kişilerin yetkilerini **geçici ve süreli** olarak birbirlerine devretmesini sağlayan, yetki zincirlerini **Neo4j Graph Database** ile yöneten ve tüm sistem hareketlerini **ELK Stack** üzerinde gerçek zamanlı izlenebilir kılan modern **Java 25 (LTS)** & **Spring Boot 3** mühendislik projesi.

---

## Öne Çıkan Özellikler

- **Polyglot Persistence & Cross-DB Güvenlik (H2/PostgreSQL + Neo4j):** Kimlik, BCrypt parola ve aktif rol verileri ilişkisel veritabanında (`users`, `roles`); süreli vekalet ilişkileri (`(:Person)-[:DELEGATED_TO]->(:Person)`) aynı `userId` ile **Neo4j 5** üzerinde benzersizlik kısıtları ve indekslerle tutulur. Kayıt sırasında Neo4j başarısız olursa H2 işlemi otomatik rollback edilir; yetki kontrolünde H2'deki güncel rol doğrulanır (**fail-closed**).
- **Sıkı Kurumsal Domain Kuralları:** Yalnızca `TEAM_LEAD → PO` doğrudan vekalet verilebilir (alt vekalet devri kapalı), döngüler ve çakışan aktif vekaletler (`409 Conflict`) yazma anında engellenir, maksimum süre politikası (`90 gün`) ve yarı açık UTC zaman sınırı (`[startDate, endDate)`) uygulanır.
- **Kaynak Bazlı Yetkilendirme & Güvenlik Sertleştirmesi:** Sahiplik kontrolü (IDOR koruması — bir vekaleti sadece onu veren `TEAM_LEAD` iptal edebilir), kısa ömürlü `HS256` JWT + sunucu tarafında `jti` iptali (`POST /api/auth/logout`), giriş/kayıt hız sınırlayıcı (`429`), `X-Request-Id` korelasyon takibi, güvenlik HTTP başlıkları (CSP, nosniff, frame-deny) ve non-root Docker konteynerleri.
- **Uçtan Uca ELK İzlenebilirliği:** `Logback` → `Logstash (JSON / TCP :5050)` → `Elasticsearch (vekalet-logs-*)` → **Kibana "Vekalet Takip Paneli"** otomatik olarak kurulur.
- **Modern Java 25 LTS & Angular 20 Dashboard:** Virtual Threads, Sealed Interfaces + Pattern Matching `switch`, Records, Unnamed Variables (`_`), interaktif SVG Neo4j Graph görselleştirici, durum/metin filtreleme ve satır içi iptal onayı.

---

## Mimari Bakış

```mermaid
flowchart LR
    User["Kullanıcı / Tarayıcı"] --> FE["Angular 20 Dashboard\nNginx Non-Root (:4200)"]
    FE -->|/api/* + JWT| BE["Spring Boot 3.5 API\nJava 25 + Virtual Threads"]
    BE -->|JPA / BCrypt| H2[("H2 Dev / PostgreSQL Prod\nusers & roles")]
    BE -->|Bolt :7687 / Cypher| NEO[("Neo4j 5 Graph DB\n[internal network]")]
    BE -.->|Async JSON Log\nTCP :5050| LS["Logstash"]
    LS --> ES[("Elasticsearch\nvekalet-logs-*")]
    ES --> KB["Kibana\nVekalet Takip Paneli"]
```

Detaylı dokümantasyon seti:
- [Mimari ve Veri Akışı](docs/ARCHITECTURE.md) · [Veritabanı & Outbox](docs/DATABASE.md) · [API Referansı](docs/API.md)
- [Güvenlik Mimarisi](docs/SECURITY.md) · [Tehdit Modeli (STRIDE)](docs/THREAT-MODEL.md) · [Test Stratejisi](docs/TESTING.md)
- [Dağıtım Rehberi](docs/DEPLOYMENT.md) · [Operasyon & Runbook](docs/OPERATIONS.md) · [Yedekleme & Geri Yükleme](docs/BACKUP-RESTORE.md) · [Felaket Kurtarma](docs/DISASTER-RECOVERY.md)
- [Production Kontrol Listesi](docs/PRODUCTION-CHECKLIST.md) · [Değişiklik Günlüğü](docs/CHANGELOG.md) · [Katkıda Bulunma](docs/CONTRIBUTING.md)

---

## Hızlı Başlangıç (Lokal Geliştirme — Docker Compose)

> Tüm lokal geliştirme portları güvenlik gereği yalnızca `127.0.0.1` arayüzüne bağlanır. Ortam değişkenlerini özelleştirmek için `.env.example` dosyasını `.env` olarak kopyalayabilirsiniz.

```bash
cp .env.example .env   # (Opsiyonel: özel lokal parolalar belirlemek için)
docker compose up -d --build
```

Servisler hazır olduğunda yerel erişim adresleri:

| Bileşen | Adres | Açıklama |
|---|---|---|
| **Angular Dashboard** | http://127.0.0.1:4200 | Ana yönetim arayüzü |
| **İlk API (Welcome)** | http://127.0.0.1:8080/api/welcome | `"Merhaba, sisteme hoş geldin!"` |
| **Swagger / OpenAPI** | http://127.0.0.1:8080/swagger-ui.html | İnteraktif API dokümantasyonu |
| **H2 Console** | http://127.0.0.1:8080/h2-console | JDBC: `jdbc:h2:mem:vekaletdb` · User: `sa` · Pass: *(boş)* |
| **Neo4j Browser** | http://127.0.0.1:7474 | User: `neo4j` · Pass: `vekalet123` *(lokal dev)* |
| **Kibana Vekalet Paneli** | http://127.0.0.1:5601/app/dashboards#/view/vekalet-takip | Canlı JSON denetim dashboard'u |

### Lokal Demo Hesapları *(Sadece Geliştirme Ortamı — Prod'da Kapalıdır)*

Açılışta `DEMO_SEED_ENABLED=true` iken 3 rol ve örnek vekalet otomatik oluşturulur (varsayılan lokal şifre: `Demo1234!`):

| Kullanıcı Adı | Ad Soyad | Rol | Test Senaryosu |
|---|---|---|---|
| `tl` | Emir Yılmaz | `TEAM_LEAD` | `PO`'lara süreli vekalet verebilir ve kendi vekaletlerini iptal edebilir |
| `tl_selin` | Selin Kaya | `TEAM_LEAD` | Sahiplik (IDOR) testi — `tl`'nin vekaletini iptal edemez (`403`) |
| `po` | Ayşe Demir | `PO` | Başlangıçta `tl`'den aktif vekaleti vardır; korumalı işlemi onaylayabilir |
| `po_can` | Can Öztürk | `PO` | Başlangıçta vekaleti yoktur; önce `403` alır, vekalet alınca onaylar |
| `user` | Mehmet Aydın | `USER` | Vekalet veremez/alamaz; başka kullanıcıların vekaletini sorgulayamaz (`403`) |

---

## Production Profili (Sertleştirilmiş Dağıtım)

Production ortamında `application-prod.properties` ve `docker-compose.prod.yml` katmanı kullanılır:
- H2 Console, Swagger UI ve demo tohumlama **kapatılır**.
- `JWT_SECRET`, `NEO4J_PASSWORD`, `DB_URL`, `ELASTIC_PASSWORD`, `KIBANA_SYSTEM_PASSWORD` ve `CORS_ALLOWED_ORIGINS` ortam değişkenleri/Secret Manager üzerinden **zorunlu** tutulur (eksikse uygulama açılmaz).
- Neo4j, Elasticsearch, Logstash, Kibana ve Backend portları host'a açılmaz (`internal: true` Docker ağı).
- Elasticsearch kimlik doğrulaması (`xpack.security.enabled=true`) etkinleştirilir.

```bash
# Tum gizli degiskenleri .env veya secret manager ile sagladiktan sonra:
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

---

## API Referansı

| Metod | Endpoint | Yetki | Açıklama |
|---|---|---|---|
| `GET` | `/api/welcome` | Açık | `"Merhaba, sisteme hoş geldin!"` + Java 25 & Virtual Threads bilgisi |
| `POST` | `/api/auth/register` | Açık (Rate-Limited) | H2'ye BCrypt ile kaydeder + aynı `userId` ile Neo4j `Person` düğümü oluşturur |
| `POST` | `/api/auth/login` | Açık (Rate-Limited) | Kimlik doğrulama & `jti` içeren kısa ömürlü `HS256` JWT üretimi |
| `POST` | `/api/auth/logout` | JWT | Mevcut JWT'yi (`jti`) sunucu tarafında anında iptal eder |
| `GET` | `/api/auth/me` | JWT | Aktif oturum kullanıcısını döner |
| `GET` | `/api/users` | JWT | `TEAM_LEAD` tüm ekibi, diğer roller yalnızca kendi kaydını görür |
| `POST` | `/api/delegations` | JWT (`TEAM_LEAD`) | `TEAM_LEAD → PO` çakışmayan süreli vekalet oluşturur (Neo4j) |
| `GET` | `/api/delegations` | JWT | Yetkili olunan vekalet kayıtlarını güncel durumlarıyla listeler |
| `DELETE` | `/api/delegations/{id}` | JWT (Sahip `TEAM_LEAD`) | Yalnızca vekaleti veren `TEAM_LEAD` kendi vekaletini iptal eder (`REVOKED`) |
| `GET` | `/api/delegations/check?userId=&at=` | JWT | Neo4j Cypher + H2 rol çapraz kontrolüyle `[start, end)` aktif yetki sorgular |
| `GET` | `/api/delegations/graph` | JWT | Kullanıcının yetkili olduğu Neo4j `Person` ve `DELEGATED_TO` graf görüntüsü |
| `POST` | `/api/delegations/protected-action` | JWT | `TEAM_LEAD` veya aktif vekaletli `PO` için korumalı onay işlemi simülasyonu |
| `GET` | `/api/audit/recent` | JWT | `TEAM_LEAD` tüm olayları, diğer roller yalnızca kendi olaylarını görür |

---

## Test ve Doğrulama

```bash
# 1. Backend birim, güvenlik (IDOR, JWT iptali, rate-limit, fail-closed) ve domain testleri
mvn -B test -f backend/pom.xml

# 2. Gerçek Neo4j Cypher entegrasyon testi (Neo4j 127.0.0.1:7687 ayaktayken)
NEO4J_IT=true mvn -B verify -f backend/pom.xml

# 3. Frontend production build
cd frontend && npm ci && npm run build

# 4. Canlı ortam smoke testi
BASE_URL=http://127.0.0.1:4200 ./scripts/dev-check.sh
```

---

## Proje Yapısı

```text
vekalet/
├── backend/                     # Java 25 + Spring Boot 3.5 API (H2/JPA, Neo4j, JWT, RateLimit, Logstash)
├── frontend/                    # Angular 20 Dashboard + İnteraktif SVG Neo4j Graph + Nginx Hardened
├── elk/                         # Elasticsearch index template, Logstash (:5050), Kibana 8.17 paneli
├── docs/                        # Mimari, domain kuralları, ER/Graph şemaları ve tehdit modeli
├── scripts/                     # Kibana otomatik kurulum ve smoke-test betikleri
├── .env.example                 # Güvenli ortam değişkeni şablonu
├── docker-compose.yml           # Lokal geliştirme yığını (127.0.0.1 izole portlar + ağ ayrımı)
├── docker-compose.prod.yml      # Sertleştirilmiş production overlay
└── .github/workflows/ci.yml     # CI/CD: Gitleaks Secret Scan + Java 25 + Neo4j IT + Angular + E2E
```

---

## Lisans

Bu proje [MIT Lisansı](LICENSE) ile lisanslanmıştır.
