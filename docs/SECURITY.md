# Güvenlik Mimarisi (`SECURITY.md`)

Bu doküman, `vekalet-sistemi` içinde fiilen uygulanmış olan kimlik doğrulama, yetkilendirme, oturum ve ağ güvenliği kontrollerini açıklar.

## 1. Kimlik Doğrulama & Hesap Güvenliği
- **Public Kayıt Kısıtı:** `POST /api/auth/register` üzerinde `role` alanı kabul edilmez; sunucu daima `USER` rolü atar. Yetkili roller (`PO`, `TEAM_LEAD`, `ADMIN`) yalnızca `ADMIN` tarafından `PATCH /api/admin/users/{id}/role` ile atanır.
- **Parola Saklama:** BCrypt (`BCryptPasswordEncoder`), minimum 8 karakter.
- **Hesap Kilitleme (Lockout):** Ardışık 5 başarısız giriş denemesinde hesap 15 dakika kilitlenir (`app.security.lockout.*`); kullanıcı numaralandırmasını önlemek için genel `401` mesajı döner.
- **TOTP MFA (RFC 6238):** `POST /api/auth/mfa/setup` → `POST /api/auth/mfa/enable` ile 6 haneli TOTP ve 8 adet tek kullanımlık SHA-256 kurtarma kodu desteklenir. MFA gizli anahtarları ve kurtarma kodları asla loglanmaz.
- **Şifre Değiştirme ve Sıfırlama:** Şifre değişimi (`POST /api/auth/change-password`) veya tek kullanımlık SHA-256 sıfırlama token'ı (`POST /api/auth/password-reset/confirm`) `authzVersion` artırarak tüm mevcut JWT ve refresh oturumlarını anında iptal eder.

## 2. JWT & Oturum Güvenliği
- **İmza & Claim'ler:** `HS256` (SHA-256 türetilmiş 256-bit anahtar), `iss=vekalet-sistemi`, `aud=vekalet-api`, `jti`, `uid`, `ver` (`authzVersion`). Token içinde güvenilen rol claim'i taşınmaz.
- **Canlı Oturum Doğrulaması:** Her korumalı istekte `SecurityConfig` veritabanından canlı olarak:
  1. `revoked_tokens` tablosunda `jti` olmadığını,
  2. Kullanıcının `enabled = true` olduğunu,
  3. `user.authzVersion == jwt.ver` olduğunu doğrular.
- **Refresh Token Rotasyonu & Reuse Detection:** `POST /api/auth/refresh` her yenilemede token'ı döndürür (SHA-256 hash saklanır). Önceden döndürülmüş/iptal edilmiş bir refresh token tekrar denenirse (`TOKEN_REUSE_DETECTED`), tüm token ailesi iptal edilir ve `authzVersion` artırılır.

## 3. Yetkilendirme & Organizasyon İzolasyonu
- **Kaynak Sahipliği (IDOR/BOLA):** Vekalet iptali yalnızca vekaleti veren `TEAM_LEAD` tarafından yapılabilir. `PO`/`USER` başka kullanıcıların vekaletini sorgulayamaz (`403`).
- **Multi-Organization İzolasyonu:** `TEAM_LEAD` yalnızca kendi organizasyonundaki kullanıcıları görebilir, vekalet verebilir, yetki sorgulayabilir ve denetim kayıtlarına erişebilir. Farklı organizasyona çapraz erişim `403` + `AUTHORIZATION_DENIED` üretir.
- **Separation of Duties (SoD):** Yönetici kendi rolünü değiştiremez; onay akışı açık organizasyonlarda vekalet isteyen kişi kendi talebini onaylayamaz.

## 4. Proxy Güven Zinciri & Dağıtık Hız Sınırlama
- **Nginx (`frontend/nginx.conf`):** `X-Forwarded-For $remote_addr` ile istemciden gelen sahte başlıkları ezer; `CSP`, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy`, `Permissions-Policy` başlıklarını ekler.
- **Spring (`ClientIpResolver`):** Yalnızca `TRUSTED_PROXIES` CIDR/IP listesindeki proxy'lerden gelen forwarding başlıklarını işler.
- **Redis Hız Sınırlama (`AuthRateLimiter`):** Atomik Lua `INCR+EXPIRE` ile `login-ip`, `login-account`, `register`, `refresh`, `password-reset` kategorilerini sınırlar (`429`). Redis kesintisinde kontrollü, bellek sınırlı yerel pencereye düşer (`vekalet.ratelimit.redis.fallback` metriği artar).
- **Production Fail-Fast (`ProductionSecurityGuard`):** `prod` profilinde H2 Console, demo seed, `jdbc:h2:` URL'si veya yer tutucu `JWT_SECRET` varsa uygulama açılmaz.

## 5. KVKK & Gizlilik Notları
- Audit loglarında parola, JWT, refresh token, MFA secret ve e-posta kaydedilmez.
- CSV dışa aktarımları (`GET /api/audit/export`) formül enjeksiyonuna karşı nötralize edilir ve `AUDIT_EXPORTED` olarak denetlenir.
- Kurumsal üretim dağıtımından önce veri saklama/imha süreleri ve aydınlatma metinleri kurum hukuk/uyum ekibiyle tamamlanmalıdır.
