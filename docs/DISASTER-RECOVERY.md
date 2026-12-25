# Felaket Kurtarma Planı (`DISASTER-RECOVERY.md`)

## Hedefler (Başlangıç Referansı — Kurum SLA'sına Göre Onaylanmalıdır)
- **RPO (Kabul Edilebilir Veri Kaybı):** Managed PostgreSQL PITR ile ≤ 5 dakika (günlük `pg_dump` ile ≤ 24 saat).
- **RTO (Geri Dönüş Süresi):** Konteyner + PostgreSQL restore + Neo4j reconcile ile ≤ 30 dakika.

## Tam Kurtarma Prosedürü
1. **Yeni Ortam / Konteynerleri Başlat:** Secret Manager üzerinden tüm üretim sırlarını yükleyerek `docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d` çalıştır.
2. **PostgreSQL Geri Yükle:** `docs/BACKUP-RESTORE.md` adımlarıyla en güncel temiz PostgreSQL yedeğini geri yükle.
3. **Flyway & Sağlık Doğrulaması:** Backend'in `/actuator/health/readiness` yanıtının `UP` olduğunu doğrula.
4. **Neo4j Projection Yeniden İnşa Et:** `ADMIN` hesabı ile `POST /api/admin/graph/reconcile` çağırarak tüm `Person` ve `DELEGATED_TO` ilişkilerini idempotent olarak yeniden oluştur.
5. **Kibana Paneli Yeniden Yükle:** `scripts/setup-kibana.py` çalıştırarak Elasticsearch template ve Kibana dashboard'unu doğrula.
6. **Doğrulama:** Login, dinamik yetki kontrolü, korumalı işlem ve audit kaydı smoke testini çalıştır.

## Sürüm Geri Alma (Rollback)
- Flyway migrasyonları **ileriye dönük ve geriye uyumlu (expand/contract)** tasarlanmıştır (`V1`, `V2` mevcut sütunları silmez).
- Uygulama geri alımında önceki imaj tag/digest'ine dönülür; veritabanı şema geri alımı gerekiyorsa yalnızca test edilmiş PostgreSQL snapshot'ından dönülür.
