-- ==============================================================================
-- V3: MFA Pending Secret Isolation, TOTP Replay Protection, AES-GCM Ciphertext
--     Column Expansion, Refresh Token Optimistic Locking, and Token Cleanup Indexes
-- Compatible with both H2 (dev/test) and PostgreSQL 17 (production).
-- ==============================================================================

ALTER TABLE users ALTER COLUMN mfa_secret SET DATA TYPE VARCHAR(256);
ALTER TABLE users ADD COLUMN mfa_pending_secret VARCHAR(256);
ALTER TABLE users ADD COLUMN mfa_pending_recovery_hashes TEXT;
ALTER TABLE users ADD COLUMN mfa_last_totp_step BIGINT;

ALTER TABLE refresh_tokens ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
CREATE INDEX idx_refresh_tokens_expires ON refresh_tokens(expires_at);
CREATE INDEX idx_password_reset_expires ON password_reset_tokens(expires_at);
CREATE INDEX idx_password_reset_user_used ON password_reset_tokens(user_id, used_at);
