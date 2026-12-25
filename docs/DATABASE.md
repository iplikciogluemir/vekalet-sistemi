# Veritabanı ve Tutarlılık Mimarisi (`DATABASE.md`)

## 1. Veri Sahipliği (Source of Truth)
- **PostgreSQL 17 (Production) / H2 (Dev & Test):** Kullanıcılar, roller, organizasyonlar, ekipler, vekaletler, onay durumları, iptal edilen JWT'ler, refresh/reset token'ları, kalıcı audit kayıtları ve transactional outbox için **tek yetkili kaynaktır (authoritative source)**.
- **Neo4j 5:** Vekalet grafiği ve yetki zinciri sorguları için **idempotent projection / read model** katmanıdır. Stale projection hiçbir zaman yetkisiz erişim üretemez; yetki kontrolü PostgreSQL/H2 üzerindeki aktif rol, organizasyon ve vekalet durumunu her seferinde çapraz doğrular.
- **Redis 7:** Yalnızca dağıtık hız sınırlama sayaçları (TTL'li geçici veri) için kullanılır; kalıcı iş verisi tutulmaz.

## 2. Flyway Migrasyonları (`ddl-auto=validate`)
- `V1__init_enterprise_schema.sql`: `roles`, `users`, `delegations` (`CHECK end_date > start_date`, `CHECK grantor_id <> delegate_id`), `revoked_tokens`, `audit_events`, `outbox_events`.
- `V2__enterprise_org_auth_workflow_outbox.sql`: `organizations`, `teams`, `refresh_tokens`, `password_reset_tokens`, kullanıcı lockout/MFA alanları, vekalet onay akışı alanları ve outbox multi-worker lease alanları (`locked_by`, `locked_until`).

## 3. Transactional Outbox & Neo4j Senkronizasyonu
1. Her kullanıcı/vekalet yazımı aynı ilişkisel DB transaction'ında `outbox_events` kaydı oluşturur.
2. Transaction commit sonrasında `afterCommit` tetikleyicisi olayı anında Neo4j'ye (`MERGE` ile idempotent) yansıtır.
3. Neo4j geçici olarak erişilemezse kayıt `PENDING` kalır; `@Scheduled` worker lease (`locked_by`/`locked_until`) alarak üstel geri çekilmeyle (`2^retry` sn, maks 10 deneme) tekrar dener ve aynı aggregate için sıralamayı korur (`CREATE` başarısızsa `REVOKE` bekler).
4. 10 denemede başarısız olan olaylar `FAILED` (dead-letter) olur; `GET /api/admin/outbox/failed`, `POST /api/admin/outbox/{id}/replay` veya `POST /api/admin/graph/reconcile` ile kurtarılır.

## 4. Neo4j Şema Kısıtları (`Neo4jSchemaInitializer`)
```cypher
CREATE CONSTRAINT person_user_id_unique IF NOT EXISTS FOR (p:Person) REQUIRE p.userId IS UNIQUE;
CREATE INDEX person_username_idx IF NOT EXISTS FOR (p:Person) ON (p.username);
CREATE INDEX delegation_id_idx IF NOT EXISTS FOR ()-[d:DELEGATED_TO]-() ON (d.delegationId);
CREATE INDEX delegation_status_idx IF NOT EXISTS FOR ()-[d:DELEGATED_TO]-() ON (d.status);
```
