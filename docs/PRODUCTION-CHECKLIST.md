# Production Hazırlık Kontrol Listesi (`PRODUCTION-CHECKLIST.md`)

Bu liste, mevcut repoda **gerçekten doğrulanmış** maddeler ile **canlı ortama çıkmadan önce hedef altyapıda tamamlanması gereken** maddeleri şeffaf biçimde ayırır.

## Kod & Otomatik Testlerle Doğrulanmış Maddeler
- [x] Backend Java 25 ile derleniyor ve tüm birim/güvenlik/domain testleri geçiyor (`mvn -B verify`).
- [x] Frontend Angular 20 production build başarılı; demo şifreleri ve `localhost` URL'leri prod bundle'da yok.
- [x] Public kayıt yetki yükseltmesi imkânsız (`role` kabul edilmez, sabit `USER`).
- [x] JWT iptali (`revoked_tokens`) ve `authzVersion` veritabanında kalıcı; restart ve rol düşürmede eski token reddedilir.
- [x] Refresh token rotasyonu ve çalınmış token aile iptali (reuse detection) test edildi.
- [x] TOTP MFA, tek kullanımlık kurtarma kodları, hesap kilitleme ve tek kullanımlık şifre sıfırlama test edildi.
- [x] Multi-organization izolasyonu ve Separation of Duties onay akışı test edildi.
- [x] Redis dağıtık atomik Lua hız sınırlaması gerçek Redis 7 üzerinde test edildi.
- [x] Vekalet paralel çakışma kilidi (`PESSIMISTIC_WRITE`) ve `[start, end)` mikrosaniye sınırları test edildi.
- [x] PostgreSQL 17 üzerinde temiz Flyway `V1` + `V2` migrasyonu ve `ddl-auto=validate` test edildi.
- [x] Transactional Outbox + Neo4j idempotent `MERGE` projection ve fail-closed (`503`) davranışı test edildi.
- [x] `docker-compose.prod.yml` içindeki hiçbir DB/Redis/Neo4j/ELK/Backend servisi host portu açmıyor.
- [x] Non-root container kullanıcıları (`appuser`, `nginx-unprivileged`), güvenlik HTTP başlıkları ve Gitleaks taraması aktif.

## Canlı Ortam Öncesi Hedef Altyapıda Tamamlanması Gerekenler (Harici / Operasyonel)
- [ ] Gerçek üretim sırlarının harici Secret Manager / KMS üzerinden sağlanması ve rotasyon takvimi.
- [ ] Edge TLS reverse proxy / WAF üzerinde geçerli üretim HTTPS sertifikası ve yenileme otomasyonu.
- [ ] Kimlik doğrulamalı + TLS'li üretim Elasticsearch/Logstash/Kibana kümesinde CA sertifika mount edilerek canlı log akışı ve `setup-kibana.py` testi.
- [ ] Harici SMTP / e-posta servisi ile `password-reset` token teslimatının bağlanması.
- [ ] Hedef donanımda gerçek trafik profiliyle yük testi (k6/Gatling) ve SLO eşiklerinin kesinleştirilmesi.
- [ ] Üretim PostgreSQL yedekleme + ayrı ortamda geri yükleme tatbikatı.
- [ ] KVKK aydınlatma metni, veri envanteri ve saklama/imha sürelerinin kurum hukuk/uyum ekibi tarafından onaylanması.
- [ ] Playwright tarayıcı E2E paketinin staging ortamında canlı koşturulması.
