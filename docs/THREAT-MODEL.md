# Tehdit Modeli (`THREAT-MODEL.md` — STRIDE)

## Güven Sınırları (Trust Boundaries)
1. **İnternet / Tarayıcı ↔ Edge Reverse Proxy (Nginx):** Güvenilmez istemci girdisi, sahte HTTP başlıkları, XSS/clickjacking yüzeyi.
2. **Edge Ağı ↔ Spring Boot Backend:** JWT doğrulama, hız sınırlama, organizasyon/sahiplik yetkilendirme sınırı.
3. **Backend ↔ İç Altyapı Ağı (`internal: true`):** PostgreSQL, Neo4j, Redis, Logstash, Elasticsearch, Kibana.

## STRIDE Risk & Önlem Matrisi

| Kategori | Tehdit Senaryosu | Uygulanan Önlem | Test Kanıtı |
|---|---|---|---|
| **Spoofing** | Sahte `X-Forwarded-For` ile rate limit aşımı | Nginx `$remote_addr` + `ClientIpResolver` CIDR kontrolü | `ClientIpResolverTest`, `VekaletUnitAndApiTest` |
| **Spoofing** | Kaba kuvvet şifre denemesi | Redis atomik hız sınırlama (`429`) + 5 denemede 15 dk hesap kilidi + TOTP MFA | `EnterpriseFeaturesTest`, `RedisRateLimiterIntegrationTest` |
| **Tampering** | Çalınmış refresh token'ın tekrar kullanımı | SHA-256 hash, rotasyon ve aile bazlı reuse detection (`authzVersion` artışı) | `EnterpriseFeaturesTest.refreshTokenRotationAndReuseDetection` |
| **Tampering** | Paralel isteklerle çakışan vekalet yaratma | Authoritative DB `PESSIMISTIC_WRITE` satır kilidi + `CHECK` kısıtları | `VekaletUnitAndApiTest.concurrentOverlappingDelegationsAllowOnlyOneCommit` |
| **Repudiation** | Kritik yetki değişikliğinin iz bırakmaması | `REQUIRES_NEW` kalıcı `audit_events` tablosu + ELK JSON + `traceId` + `sourceIp` | `VekaletUnitAndApiTest`, `EnterpriseFeaturesTest` |
| **Information Disclosure** | IDOR / başka kullanıcının veya organizasyonun verisini okuma | Servis katmanında organizasyon + sahiplik kontrolü, prod bundle sızıntı taraması | `EnterpriseFeaturesTest.enforcesStrictCrossOrganizationIsolation` |
| **Denial of Service** | Sınırsız graph taraması veya Redis/Neo4j kesintisi | Cypher depth `*1..3` + `LIMIT`, bounded local fallback, Outbox exponential backoff | `VekaletUnitAndApiTest` |
| **Elevation of Privilege** | Public kayıtta `TEAM_LEAD`/`ADMIN` rolü alma veya alt vekalet devri | `RegisterRequest`'te rol yok (sabit `USER`), alt vekalet engelli, SoD onay kuralı | `VekaletUnitAndApiTest.publicRegisterPreventsRoleEscalation` |
