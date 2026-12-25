# API Referansı (`API.md`)

Tüm hatalar **RFC 7807 / 9457 Problem Details** (`application/problem+json`, `traceId` ve `timestamp` alanlarıyla) formatında döner. Her istek/yanıtta `X-Request-Id` taşınır.

## Kimlik & Oturum (`/api/auth`)
| Metod | Uç | Yetki | Açıklama |
|---|---|---|---|
| `GET` | `/api/welcome` | Açık | Sistem karşılama mesajı, Java sürümü ve Virtual Threads bilgisi |
| `POST` | `/api/auth/register` | Açık (10/dk) | Yeni `USER` hesabı oluşturur (`role` alanı kabul edilmez) |
| `POST` | `/api/auth/login` | Açık (20/dk) | Access JWT + Refresh Token üretir (MFA açıksa `totpCode` zorunlu) |
| `POST` | `/api/auth/refresh` | Açık (30/dk) | Refresh token döndürür; tekrar kullanımda tüm aileyi iptal eder |
| `POST` | `/api/auth/logout` | JWT | Access JWT (`jti`) ve tüm refresh token'ları kalıcı iptal eder |
| `POST` | `/api/auth/change-password` | JWT | Şifre değiştirir, önceki oturumları sonlandırır |
| `POST` | `/api/auth/password-reset/request` | Açık (5/dk) | Tek kullanımlık sıfırlama talebi (genel `202` yanıtı) |
| `POST` | `/api/auth/password-reset/confirm` | Açık (10/dk) | Token ile yeni şifre belirler |
| `POST` | `/api/auth/mfa/setup` | JWT | TOTP secret, `otpauth://` URI ve 8 kurtarma kodu üretir |
| `POST` | `/api/auth/mfa/enable` | JWT | TOTP kodunu doğrulayıp MFA'yı açar |
| `POST` | `/api/auth/mfa/disable` | JWT | Parola + TOTP doğrulamasıyla MFA'yı kapatır |
| `GET` | `/api/auth/me` | JWT | Aktif oturum kullanıcısı |

## Organizasyon & Kullanıcılar (`/api/organizations`, `/api/users`)
| Metod | Uç | Yetki | Açıklama |
|---|---|---|---|
| `GET` | `/api/organizations/current` | JWT | Kullanıcının kendi organizasyonu ve ekipleri |
| `GET` | `/api/users` | JWT | `ADMIN`: tümü, `TEAM_LEAD`: kendi organizasyonu, `PO`/`USER`: kendisi |
| `GET` | `/api/users/{id}` | JWT | Kapsam içi kullanıcı detayı |

## Vekalet & Dinamik Yetki (`/api/delegations`)
| Metod | Uç | Yetki | Açıklama |
|---|---|---|---|
| `POST` | `/api/delegations` | JWT (`TEAM_LEAD`) | Aynı organizasyondaki `PO`'ya çakışmayan süreli vekalet oluşturur |
| `POST` | `/api/delegations/{id}/approve` | JWT (`TEAM_LEAD`/`ADMIN`) | `PENDING_APPROVAL` talebi onaylar (SoD: isteyen onaylayamaz) |
| `POST` | `/api/delegations/{id}/reject` | JWT (`TEAM_LEAD`/`ADMIN`) | `PENDING_APPROVAL` talebi gerekçeyle reddeder |
| `GET` | `/api/delegations` | JWT | Rol/organizasyon kapsamındaki vekalet kayıtları |
| `DELETE` | `/api/delegations/{id}` | JWT (Sahip `TEAM_LEAD`) | Yalnızca vekaleti veren `TEAM_LEAD` iptal edebilir (`REVOKED`) |
| `GET` | `/api/delegations/check?userId=&at=` | JWT | Neo4j Cypher + DB çapraz doğrulamasıyla `[start, end)` aktif yetki sorgular |
| `GET` | `/api/delegations/graph` | JWT | Kapsamlı Neo4j düğüm ve kenar görüntüsü |
| `POST` | `/api/delegations/protected-action` | JWT | `TEAM_LEAD` veya aktif vekaletli `PO` korumalı aksiyon simülasyonu |

## Denetim & Yönetim (`/api/audit`, `/api/admin`)
| Metod | Uç | Yetki | Açıklama |
|---|---|---|---|
| `GET` | `/api/audit/recent?page=&limit=&eventType=&outcome=&actor=` | JWT | Kalıcı DB'den sayfalı/filtreli denetim sorgusu |
| `GET` | `/api/audit/export` | JWT (`ADMIN`/`TEAM_LEAD`) | CSV denetim dışa aktarımı (`AUDIT_EXPORTED` kaydı oluşturur) |
| `GET/POST/PATCH` | `/api/admin/organizations/**` | `ADMIN` | Organizasyon ve ekip yönetimi, onay zorunluluğu ayarı |
| `PATCH` | `/api/admin/users/{id}/role` | `ADMIN` | Rol atama (`authzVersion` artırır) |
| `PATCH` | `/api/admin/users/{id}/organization` | `ADMIN` | Organizasyon/ekip atama |
| `PATCH` | `/api/admin/users/{id}/status` | `ADMIN` | Hesap aktif/pasif yapma |
| `POST` | `/api/admin/users/{id}/force-logout` | `ADMIN` | Tüm oturumları anında sonlandırma |
| `POST` | `/api/admin/users/{id}/mfa-reset` | `ADMIN` | Kullanıcı MFA sıfırlama |
| `POST` | `/api/admin/graph/reconcile` | `ADMIN` | Neo4j projection'ı DB ile idempotent uzlaştırma |
| `GET/POST` | `/api/admin/outbox/failed`, `/{id}/replay` | `ADMIN` | Dead-letter outbox olaylarını inceleme ve yeniden işleme |
