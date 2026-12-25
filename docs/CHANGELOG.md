# Değişiklik Günlüğü (`CHANGELOG.md`)

## [2.0.0] - 2026-12-26 — Enterprise Transformation
### Eklenenler
- **Organizasyon & Ekip İzolasyonu (`V2` Flyway):** `organizations` ve `teams` tabloları, çapraz organizasyon erişim engeli ve organizasyon bazlı onay/maksimum süre ayarları.
- **Vekalet Onay Akışı:** `PENDING_APPROVAL` → `APPROVED` / `REJECTED` geçişleri ve Separation of Duties (talep eden kendi talebini onaylayamaz).
- **Kurumsal Kimlik Güvenliği:** Refresh token rotasyonu + reuse detection (aile iptali), 5 hatada hesap kilitleme, şifre değiştirme/sıfırlama, RFC 6238 TOTP MFA + tek kullanımlık SHA-256 kurtarma kodları, ADMIN rol/hesap/MFA yönetimi.
- **Redis Dağıtık Hız Sınırlama:** Atomik Lua `INCR+EXPIRE` ile kategori bazlı dağıtık hız sınırlama (`redis:7.4-alpine`) ve kontrollü yerel fallback.
- **Transactional Outbox & Kalıcı Audit:** Multi-worker lease (`locked_by`, `locked_until`), aggregate bazlı sıralama, dead-letter inceleme/replay, kalıcı `audit_events` filtreleme ve CSV dışa aktarma.
- **Gözlemlenebilirlik & Prod Sertleştirmesi:** Prometheus metrikleri (`/actuator/prometheus`), liveness/readiness probları, `ProductionSecurityGuard`, ELK prod auth/TLS (`vekalet-prod.conf`, `setup-kibana.py`), Angular dev/prod ortam ayrımı ve bundle sızıntı denetimi.
- **CI/CD & Yönetişim:** PostgreSQL 17 + Neo4j 5.26 + Redis 7 entegrasyon testleri, tam yaşam döngüsü E2E, Prod Compose port denetimi, Gitleaks, Dependabot, CODEOWNERS ve kurumsal dokümantasyon seti.

## [1.0.0] - 2026-12-25 — İlk Sürüm
- Java 25, Spring Boot 3.5, H2, Neo4j 5, ELK Stack (Logstash + Elasticsearch + Kibana Vekalet Takip Paneli) ve Angular 20 Dashboard temeli.
