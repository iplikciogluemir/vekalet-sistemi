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

- **Polyglot Persistence (H2 + Neo4j):** Kimlik, parola (BCrypt) ve rol verileri **H2 In-Memory** ilişkisel veritabanında (`users`, `roles`); kullanıcılar arası süreli vekalet ilişkileri (`(:Person)-[:DELEGATED_TO]->(:Person)`) aynı `userId` ile **Neo4j Graph** üzerinde tutulur.
- **Sıkı Kurumsal Rol Kısıtı:** Yalnızca `TEAM_LEAD` rolündeki kullanıcılar, `PO` rolündeki kullanıcılara geçerli bir tarih aralığı (`LocalDateTime startDate` – `endDate`) ile vekalet verebilir. Kural ihlalleri reddedilir ve güvenlik denetimi için ELK'ye `DELEGATION_REJECTED` olarak loglanır.
- **Dinamik Cypher Yetki Kontrolü:** Her yetki sorgusunda (`GET /api/delegations/check`) ve korumalı işlemde (`POST /api/delegations/protected-action`), Neo4j üzerinde canlı Cypher sorgusu çalışarak *"X kişisinin şu an aktif bir vekaleti var mı?"* sorusu milisaniyeler içinde yanıtlanır.
- **Uçtan Uca ELK İzlenebilirliği:** `Logback` → `Logstash (JSON / TCP :5050)` → `Elasticsearch (vekalet-logs-*)` → **Kibana "Vekalet Takip Paneli"** otomatik olarak yapılandırılır.
- **Modern Java 25 LTS:** Virtual Threads (`spring.threads.virtual.enabled=true`), Sealed Interfaces + Exhaustive Pattern Matching `switch`, Records, Unnamed Variables (`_`) ve Text Block Cypher sorguları.
- **İnteraktif Angular 20 Dashboard:** Giriş/Kayıt, tek tıkla demo kullanıcılar, canlı **SVG Neo4j Graph görselleştirici**, vekalet verme/iptal, Cypher yetki sorgulama, korumalı onay simülatörü ve canlı ELK denetim akışı.

---

## Mimari Bakış

```mermaid
flowchart LR
    User["Kullanıcı / Tarayıcı"] --> FE["Angular 20 Dashboard\nhttp://localhost:4200"]
    FE -->|/api/* + JWT| BE["Spring Boot 3.5 API\nJava 25 + Virtual Threads\nhttp://localhost:8080"]
    BE -->|JPA / BCrypt| H2[("H2 Database\n/h2-console")]
    BE -->|Bolt :7687 / Cypher| NEO[("Neo4j 5 Graph DB\nhttp://localhost:7474")]
    BE -.->|Async JSON Log\nTCP :5050| LS["Logstash"]
    LS --> ES[("Elasticsearch\n:9200")]
    ES --> KB["Kibana\nVekalet Takip Paneli\nhttp://localhost:5601"]
```

Detaylı ER + Graph veri şemaları ve Cypher sorguları için [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) dosyasına göz atabilirsiniz.

---

## Hızlı Başlangıç (Tek Komut — Docker Compose)

Tüm yığını (**Neo4j + Elasticsearch + Logstash + Kibana + Otomatik Kibana Paneli + Spring Boot Backend + Angular Frontend**) tek komutla ayağa kaldırın:

```bash
docker compose up -d --build
```

Servisler hazır olduğunda erişim adresleri:

| Bileşen | Adres | Açıklama |
|---|---|---|
| **Angular Dashboard** | http://localhost:4200 | Ana yönetim arayüzü |
| **Backend API & İlk API** | http://localhost:8080/api/welcome | `"Merhaba, sisteme hoş geldin!"` |
| **Swagger / OpenAPI** | http://localhost:8080/swagger-ui.html | İnteraktif API dokümantasyonu |
| **H2 Console** | http://localhost:8080/h2-console | JDBC URL: `jdbc:h2:mem:vekaletdb` · User: `sa` · Pass: *(boş)* |
| **Neo4j Browser** | http://localhost:7474 | User: `neo4j` · Pass: `vekalet123` |
| **Kibana Vekalet Paneli** | http://localhost:5601/app/dashboards#/view/vekalet-takip | Canlı JSON denetim dashboard'u |

### Hazır Demo Hesapları

Uygulama açılışta 3 rolü ve örnek vekalet ilişkisiyle demo kullanıcıları otomatik oluşturur (tüm şifreler: `Demo1234!`):

| Kullanıcı Adı | Ad Soyad | Rol | Test Senaryosu |
|---|---|---|---|
| `tl` | Emir Yılmaz | `TEAM_LEAD` | PO'lara süreli vekalet verebilir ve iptal edebilir |
| `tl_selin` | Selin Kaya | `TEAM_LEAD` | İkinci takım lideri |
| `po` | Ayşe Demir | `PO` | Başlangıçta `tl`'den aktif vekaleti vardır; korumalı işlemi onaylayabilir |
| `po_can` | Can Öztürk | `PO` | Başlangıçta vekaleti yoktur; önce 403 alır, vekalet alınca onaylar |
| `user` | Mehmet Aydın | `USER` | Vekalet veremez ve alamaz (rol kısıtı + ELK `DELEGATION_REJECTED` testi) |

---

## Lokal Geliştirme (Neo4j Desktop & Manuel ELK ile)

Docker yerine bileşenleri yerel makinenizde çalıştırmak için:

### 1. Gereksinimler
- **Java 25 (LTS)** (Eclipse Temurin 25) & **Maven 3.9+**
- **Neo4j Desktop / Neo4j 5** (`bolt://localhost:7687`, kullanıcı `neo4j`, şifre `vekalet123`)
- **ELK Stack** (opsiyonel — Logstash `elk/logstash/vekalet.conf` ile `:5050` portunu dinler)
- **Node.js 22+** (Angular arayüzü için)

### 2. Backend'i Başlatma
```bash
cd backend
mvn spring-boot:run
```
> Farklı Neo4j veya Logstash bilgileri kullanıyorsanız `NEO4J_URI`, `NEO4J_USER`, `NEO4J_PASSWORD`, `LOGSTASH_HOST`, `LOGSTASH_PORT` ortam değişkenleriyle `application.properties` değerlerini geçersiz kılabilirsiniz.

### 3. Kibana "Vekalet Takip Paneli"ni Otomatik Yükleme
Lokal Elasticsearch (`:9200`) ve Kibana (`:5601`) çalışıyorken:
```bash
python3 scripts/setup-kibana.py
```

### 4. Angular Arayüzünü Başlatma
```bash
cd frontend
npm install
npm start
```
Arayüz `http://localhost:4200` adresinde açılır ve `/api` isteklerini otomatik olarak `http://localhost:8080` adresine yönlendirir.

---

## API Referansı

| Metod | Endpoint | Yetki | Açıklama |
|---|---|---|---|
| `GET` | `/api/welcome` | Açık | `"Merhaba, sisteme hoş geldin!"` + Java 25 & Virtual Threads bilgisi |
| `POST` | `/api/auth/register` | Açık | H2'ye BCrypt ile kaydeder + aynı `userId` ile Neo4j `Person` düğümü oluşturur |
| `POST` | `/api/auth/login` | Açık | Kimlik doğrulama & JWT Bearer token üretimi |
| `GET` | `/api/auth/me` | JWT | Aktif oturum kullanıcısını döner |
| `GET` | `/api/users` | JWT | Tüm kullanıcıları ve rollerini listeler |
| `POST` | `/api/delegations` | JWT (`TEAM_LEAD`) | `TEAM_LEAD → PO` süreli vekalet oluşturur (Neo4j `DELEGATED_TO`) |
| `GET` | `/api/delegations` | JWT | Tüm vekalet kayıtlarını güncel durumlarıyla (`ACTIVE`, `SCHEDULED`, `EXPIRED`, `REVOKED`) listeler |
| `DELETE` | `/api/delegations/{id}` | JWT (`TEAM_LEAD`) | Aktif vekaleti iptal eder (`REVOKED`) |
| `GET` | `/api/delegations/check?userId=&at=` | JWT | Neo4j Cypher ile dinamik aktif vekalet ve yetki zinciri sorgular |
| `GET` | `/api/delegations/graph` | JWT | Neo4j `Person` düğümleri ve `DELEGATED_TO` kenarlarının graf anlık görüntüsü |
| `POST` | `/api/delegations/protected-action` | JWT | `TEAM_LEAD` veya aktif vekaletli `PO` için korumalı onay işlemi simülasyonu |
| `GET` | `/api/audit/recent` | JWT | ELK'ye akan son yapılandırılmış denetim olayları |

---

## Test ve Doğrulama

```bash
# 1. Backend birim ve API akış testleri (H2 + JWT + rol kısıtları + dinamik yetki kontrolü)
mvn -B test -f backend/pom.xml

# 2. Gerçek Neo4j Cypher entegrasyon testi (Neo4j localhost:7687 ayaktayken)
NEO4J_IT=true mvn -B verify -f backend/pom.xml

# 3. Frontend production build kontrolü
cd frontend && npm ci && npm run build

# 4. Canlı ortam smoke testi (backend ayaktayken)
./scripts/dev-check.sh
```

---

## Proje Yapısı

```text
vekalet/
├── backend/                     # Java 25 + Spring Boot 3.5 API (H2, Neo4j, JWT, Logstash)
│   ├── src/main/java/com/vekalet/
│   │   ├── api/                 # /api/welcome ilk adım endpoint'i
│   │   ├── audit/               # Yapılandırılmış ELK JSON audit servisi
│   │   ├── config/              # Security, JWT, H2/Neo4j Persistence, Swagger, Error Handling
│   │   ├── delegation/          # Neo4j Person/Cypher Gateway, Java 25 sealed kurallar, Dinamik Yetki
│   │   └── user/                # H2 User & Role entity'leri, Auth, DemoDataSeeder
│   └── src/test/java/com/vekalet/
├── frontend/                    # Angular 20 Dashboard + İnteraktif SVG Neo4j Graph
├── elk/                         # Elasticsearch index template, Logstash pipeline, Kibana paneli
├── docs/                        # Mimari, ER & Graph şema çizimleri, Cypher referansı
├── scripts/                     # Kibana otomatik kurulum ve smoke-test betikleri
├── docker-compose.yml           # Tüm stack tek komut kurulum
└── .github/workflows/ci.yml     # GitHub Actions CI/CD (Java 25 + Neo4j + Angular + E2E ELK)
```

---

## Lisans

Bu proje [MIT Lisansı](LICENSE) ile lisanslanmıştır.
