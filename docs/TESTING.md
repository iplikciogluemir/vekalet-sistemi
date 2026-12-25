# Test Stratejisi ve Komutları (`TESTING.md`)

## Test Katmanları

| Katman | Test Sınıfları / Dosyalar | Komut |
|---|---|---|
| **Birim & Güvenlik (H2 + MockMvc)** | `VekaletUnitAndApiTest`, `EnterpriseFeaturesTest`, `ClientIpResolverTest`, `ProductionSecurityGuardTest` | `mvn -B test -f backend/pom.xml` |
| **Gerçek Neo4j 5 Cypher IT** | `Neo4jDelegationIntegrationTest` | `NEO4J_IT=true mvn -B verify -f backend/pom.xml` |
| **Gerçek PostgreSQL 17 + Flyway IT** | `PostgresFlywayIntegrationTest` | `POSTGRES_IT=true SPRING_DATASOURCE_URL=... mvn -B test -f backend/pom.xml -Dtest=PostgresFlywayIntegrationTest` |
| **Gerçek Redis 7 Rate Limit IT** | `RedisRateLimiterIntegrationTest` | `REDIS_IT=true mvn -B test -f backend/pom.xml -Dtest=RedisRateLimiterIntegrationTest` |
| **Frontend Birim & Prod Sızıntı Denetimi** | `frontend/environment.spec.mjs` + `ng build --configuration production` | `cd frontend && npm test && npm run build` |
| **Playwright Tarayıcı E2E** | `frontend/e2e/delegation.spec.ts` | `npx playwright test` *(canlı stack ayaktayken)* |
| **Canlı Stack Smoke Testi** | `scripts/dev-check.sh` | `BASE_URL=http://127.0.0.1:4200 ./scripts/dev-check.sh` |

## Kapsanan Kritik Güvenlik & Domain Senaryoları
- Public `/api/auth/register` üzerinde `role=TEAM_LEAD`/`ADMIN` gönderilse bile sabit `USER` atanması.
- Cross-organization izolasyonu: Org A `TEAM_LEAD`, Org B kullanıcılarını okuyamaz, yetki sorgulayamaz ve vekalet veremez (`403`).
- Onay akışı (`PENDING_APPROVAL` → `APPROVED`) ve Separation of Duties (talep eden kendini onaylayamaz: `403`).
- Refresh token rotasyonu ve çalınmış token tekrar kullanımında tüm oturum ailesinin iptali (`TOKEN_REUSE_DETECTED`).
- TOTP MFA kurulumu, doğrulaması, tek kullanımlık kurtarma kodu tüketimi ve admin MFA sıfırlama.
- 5 başarısız girişte hesap kilitleme, tek kullanımlık şifre sıfırlama ve eski JWT'lerin anında iptali (`authzVersion`).
- Sahte `X-Forwarded-For` ile rate limit atlatma girişiminin reddedilmesi (`429`).
- 8 paralel thread ile çakışan vekalet yaratma yarışı (tam 1 commit + 7 × `409 Conflict`).
- Neo4j kesintisinde Outbox `PENDING` birikimi, fail-closed (`503`) yetki reddi ve uzlaştırma kurtarması.
