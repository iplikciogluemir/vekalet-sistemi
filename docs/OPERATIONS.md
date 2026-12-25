# Operasyon ve İzlenebilirlik Rehberi (`OPERATIONS.md`)

## 1. Sağlık Kontrolleri (Probes)
- **Liveness:** `GET /actuator/health/liveness`
- **Readiness:** `GET /actuator/health/readiness`
- **Genel Sağlık:** `GET /actuator/health` (detaylar dışa kapalıdır: `show-details=never`)
- **Graceful Shutdown:** `server.shutdown=graceful` (20 sn aktif istek tamamlama süresi).

## 2. Prometheus Metrikleri
`GET /actuator/prometheus` (`ADMIN` yetkili veya iç izleme ağı):
- `vekalet_auth_login_success_total`, `vekalet_auth_login_failure_total`
- `vekalet_delegation_granted_total`, `vekalet_delegation_denied_total`, `vekalet_delegation_revoked_total`
- `vekalet_ratelimit_rejected_total`, `vekalet_ratelimit_redis_fallback_total`
- `vekalet_outbox_pending`, `vekalet_outbox_failed`
- Standart Spring Boot HTTP, JVM, GC ve HikariCP havuz metrikleri.

## 3. Olay Müdahale Runbook Özeti

| Olay | Kontrol | Müdahale |
|---|---|---|
| **Neo4j Erişilemiyor** | `docker compose ps neo4j` & `vekalet_outbox_pending` | Yetki kontrolleri otomatik **fail-closed (`503`)** olur. Neo4j açılınca outbox otomatik yansıtır; gerekirse `POST /api/admin/graph/reconcile` çağırın. |
| **Outbox Dead-Letter (`FAILED` > 0)** | `GET /api/admin/outbox/failed` | Kök nedeni giderip `POST /api/admin/outbox/{id}/replay` ile güvenli yeniden işleyin. |
| **Redis Kesintisi** | `vekalet_ratelimit_redis_fallback_total` artışı | Hız sınırlayıcı geçici olarak yerel bellekli pencereye düşer; Redis'i yeniden başlatın. |
| **Şüpheli Hesap Ele Geçirme** | `GET /api/audit/recent?actor=<user>` | `POST /api/admin/users/{id}/force-logout` veya `PATCH /api/admin/users/{id}/status` (`enabled=false`) ile tüm oturumları anında kesin. |
| **JWT Secret Sızıntısı** | Acil rotasyon | Yeni `JWT_SECRET` tanımlayıp backend'i yeniden başlatın (tüm mevcut JWT'ler anında geçersiz olur). |
