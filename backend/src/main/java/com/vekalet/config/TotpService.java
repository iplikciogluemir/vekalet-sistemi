package com.vekalet.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

/**
 * RFC 6238 TOTP (HMAC-SHA1, 6 digits, 30s step with +-1 drift and replay-step tracking),
 * AES-256-GCM at-rest encryption for TOTP secrets, URL-safe otpauth URI generation,
 * and high-entropy 12-character recovery codes (BCrypt-hashed in UserService).
 */
@Service
public class TotpService {

    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final String RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // 32 chars = 5 bits/char
    private static final long STEP_SECONDS = 30L;
    private static final int CODE_DIGITS = 6;
    private static final String ENC_PREFIX = "enc:v1:";
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;

    private final SecureRandom secureRandom = new SecureRandom();
    private final Clock clock;
    private final SecretKeySpec aesKey;

    public TotpService(
            Clock clock,
            @Value("${app.mfa.encryption-key:${app.jwt.secret:local-dev-only-change-before-deploy-vekalet-java25-neo4j!}}")
            String encryptionKeyMaterial
    ) {
        this.clock = clock;
        this.aesKey = deriveAes256Key(encryptionKeyMaterial);
    }

    public String generateSecret() {
        byte[] bytes = new byte[20]; // 160-bit RFC 4226 recommended secret
        secureRandom.nextBytes(bytes);
        return encodeBase32(bytes);
    }

    public String encryptSecret(String plaintextBase32Secret) {
        if (plaintextBase32Secret == null || plaintextBase32Secret.isBlank()) {
            return null;
        }
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintextBase32Secret.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
            return ENC_PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception ex) {
            throw new IllegalStateException("MFA secret sifrelenemedi", ex);
        }
    }

    public String decryptSecret(String storedSecret) {
        if (storedSecret == null || storedSecret.isBlank()) {
            return null;
        }
        if (!storedSecret.startsWith(ENC_PREFIX)) {
            return storedSecret; // Legacy plaintext compatibility if any pre-V3 record exists
        }
        try {
            byte[] combined = Base64.getDecoder().decode(storedSecret.substring(ENC_PREFIX.length()));
            byte[] iv = new byte[GCM_IV_BYTES];
            byte[] ciphertext = new byte[combined.length - GCM_IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_BYTES);
            System.arraycopy(combined, GCM_IV_BYTES, ciphertext, 0, ciphertext.length);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("MFA secret cozulurken hata olustu", ex);
        }
    }

    public String buildOtpAuthUri(String username, String secret) {
        String encodedUser = URLEncoder.encode(username, StandardCharsets.UTF_8).replace("+", "%20");
        return "otpauth://totp/VekaletSistemi:" + encodedUser
                + "?secret=" + secret
                + "&issuer=VekaletSistemi&algorithm=SHA1&digits=6&period=30";
    }

    /**
     * Generates 12-character (60 bits entropy) recovery codes formatted as XXXX-XXXX-XXXX.
     */
    public List<String> generateRecoveryCodes(int count) {
        List<String> codes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            StringBuilder sb = new StringBuilder(14);
            for (int c = 0; c < 12; c++) {
                if (c > 0 && c % 4 == 0) {
                    sb.append('-');
                }
                sb.append(RECOVERY_ALPHABET.charAt(secureRandom.nextInt(RECOVERY_ALPHABET.length())));
            }
            codes.add(sb.toString());
        }
        return codes;
    }

    public String hashSecretToken(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public String currentCode(String base32Secret) {
        long counter = Instant.now(clock).getEpochSecond() / STEP_SECONDS;
        return generateCodeForCounter(base32Secret, counter);
    }

    public boolean verifyCode(String base32Secret, String candidateCode) {
        return verifyCodeAndGetStep(base32Secret, candidateCode, null).isPresent();
    }

    /**
     * Verifies candidate TOTP code and enforces replay protection against lastUsedStep.
     * Returns the matched time step on success, or empty if invalid or already used.
     */
    public OptionalLong verifyCodeAndGetStep(String base32Secret, String candidateCode, Long lastUsedStep) {
        if (base32Secret == null || base32Secret.isBlank() || candidateCode == null) {
            return OptionalLong.empty();
        }
        String normalized = candidateCode.replaceAll("\\s+", "");
        if (!normalized.matches("\\d{6}")) {
            return OptionalLong.empty();
        }
        long currentStep = Instant.now(clock).getEpochSecond() / STEP_SECONDS;
        for (long drift = -1; drift <= 1; drift++) {
            long step = currentStep + drift;
            if (lastUsedStep != null && step <= lastUsedStep) {
                continue; // Prevent replay within the same or earlier time window
            }
            String expected = generateCodeForCounter(base32Secret, step);
            if (MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    normalized.getBytes(StandardCharsets.UTF_8))) {
                return OptionalLong.of(step);
            }
        }
        return OptionalLong.empty();
    }

    private static SecretKeySpec deriveAes256Key(String material) {
        try {
            byte[] key = MessageDigest.getInstance("SHA-256")
                    .digest(("vekalet-mfa-aes256:" + material).getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(key, "AES");
        } catch (Exception ex) {
            throw new IllegalStateException("AES key derivation failed", ex);
        }
    }

    private String generateCodeForCounter(String base32Secret, long counter) {
        try {
            byte[] key = decodeBase32(base32Secret);
            byte[] data = ByteBuffer.allocate(8).putLong(counter).array();
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(data);

            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            int otp = binary % 1_000_000;
            return String.format(Locale.ROOT, "%0" + CODE_DIGITS + "d", otp);
        } catch (Exception ex) {
            throw new IllegalStateException("TOTP calculation failed", ex);
        }
    }

    private static String encodeBase32(byte[] data) {
        StringBuilder out = new StringBuilder((data.length * 8 + 4) / 5);
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                int index = (buffer >> (bitsLeft - 5)) & 0x1F;
                bitsLeft -= 5;
                out.append(BASE32_ALPHABET.charAt(index));
            }
        }
        if (bitsLeft > 0) {
            int index = (buffer << (5 - bitsLeft)) & 0x1F;
            out.append(BASE32_ALPHABET.charAt(index));
        }
        return out.toString();
    }

    private static byte[] decodeBase32(String input) {
        String clean = input.replace("=", "").replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        int byteCount = (clean.length() * 5) / 8;
        byte[] result = new byte[byteCount];
        int buffer = 0;
        int bitsLeft = 0;
        int idx = 0;
        for (int i = 0; i < clean.length(); i++) {
            int val = BASE32_ALPHABET.indexOf(clean.charAt(i));
            if (val < 0) {
                throw new IllegalArgumentException("Invalid Base32 character");
            }
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                result[idx++] = (byte) ((buffer >> (bitsLeft - 8)) & 0xFF);
                bitsLeft -= 8;
            }
        }
        return result;
    }
}
