# Dağıtım Rehberi (`DEPLOYMENT.md`)

## 1. Lokal Geliştirme Ortamı
```bash
cp .env.example .env
docker compose up -d --build
```
Tüm host portları yalnızca `127.0.0.1` arayüzüne bağlıdır (`4200`, `8080`, `7474`, `7687`, `6379`, `5050`, `9200`, `5601`).

## 2. Production Dağıtımı (`docker-compose.prod.yml`)
Production katmanı:
- `SPRING_PROFILES_ACTIVE=prod` (`ProductionSecurityGuard` güvensiz ayarları açılışta reddeder).
- Kalıcı **PostgreSQL 17** (`postgres:17-alpine`) + Flyway + `ddl-auto=validate`.
- Şifreli **Redis 7** (`--requirepass`) + `allkeys-lru` bellek limiti.
- Kimlik doğrulamalı **Elasticsearch 8** (`xpack.security.enabled=true`) + TLS/kimlik doğrulamalı **Logstash** (`vekalet-prod.conf`) + kimlik doğrulamalı **Kibana**.
- **Sıfır dışa açık iç port:** `postgres`, `redis`, `neo4j`, `elasticsearch`, `logstash`, `kibana` ve `backend` yalnızca `internal: true` ağındadır.
- Angular **production** build (`BUILD_CONFIGURATION=production`): demo şifreleri ve `localhost` linkleri içermez.

### Zorunlu Production Ortam Değişkenleri
`.env` veya Secret Manager üzerinden sağlanmalıdır (eksikse Compose veya uygulama başlamaz):
- `JWT_SECRET` (min 32 karakter rastgele, örn. `openssl rand -base64 48`)
- `DB_USER`, `DB_PASSWORD`, `DB_URL` (`jdbc:postgresql://postgres:5432/vekalet`)
- `NEO4J_USER`, `NEO4J_PASSWORD`
- `REDIS_PASSWORD`
- `ELASTIC_PASSWORD`, `KIBANA_SYSTEM_PASSWORD`, `LOGSTASH_ES_USER`, `LOGSTASH_ES_PASSWORD`
- `CORS_ALLOWED_ORIGINS` (örn. `https://vekalet.kurum.com.tr`)
- `TRUSTED_PROXIES` (edge TLS reverse proxy CIDR'ı)

### Başlatma & Doğrulama
```bash
docker compose -f docker-compose.yml -f docker-compose.prod.yml config -q
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```
Edge TLS sonlandırma (Let's Encrypt / kurumsal sertifika) ön taraftaki reverse proxy (Nginx/Caddy/Traefik/Cloud LB) üzerinden `127.0.0.1:4200` hedefine yönlendirilmelidir.
