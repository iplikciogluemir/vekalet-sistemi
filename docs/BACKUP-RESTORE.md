# Yedekleme ve Geri Yükleme (`BACKUP-RESTORE.md`)

## 1. PostgreSQL (Authoritative Source — Kritik Yedek)
### Yedek Alma (Şifreli / Sıkıştırılmış)
```bash
docker exec vekalet-postgres pg_dump -U "$DB_USER" -d "${POSTGRES_DB:-vekalet}" -Fc \
  > "backup-postgres-$(date -u +%Y%m%dT%H%M%SZ).dump"
```
### Geri Yükleme
```bash
cat backup-postgres-YYYYMMDDTHHMMSSZ.dump | \
  docker exec -i vekalet-postgres pg_restore -U "$DB_USER" -d "${POSTGRES_DB:-vekalet}" --clean --if-exists
```
> **Not:** Yedek dosyalarını üretim sunucusu dışındaki şifreli bir nesne deposunda (S3/GCS/MinIO KMS şifreli) saklayın ve en az 3 ayda bir izole test ortamında restore tatbikatı yapın.

## 2. Neo4j Projection Kurtarma
Neo4j bir read-model / projection olduğu için PostgreSQL geri yüklendikten sonra tüm graph düğümleri ve vekalet kenarları tek komutla idempotent olarak yeniden oluşturulabilir:
```bash
curl -sf -X POST http://127.0.0.1:4200/api/admin/graph/reconcile \
  -H "Authorization: Bearer $ADMIN_JWT"
```

## 3. Redis
Redis yalnızca geçici hız sınırlama sayaçları tutar (`allkeys-lru`, TTL'li). Kalıcı yedekleme gerektirmez; yeniden başlatmada sayaçlar temiz başlar.

## 4. Elasticsearch / Audit Arşivi
Asıl kalıcı denetim kaydı PostgreSQL `audit_events` tablosundadır. Elasticsearch snapshot politikası kurumsal saklama süresine göre ILM ile yapılandırılmalıdır.
