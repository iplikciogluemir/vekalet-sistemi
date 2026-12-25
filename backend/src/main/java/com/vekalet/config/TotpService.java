package com.vekalet.config;

import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * RFC 6238 TOTP (HMAC-SHA1, 6 digits, 30-second window with +-1 step drift tolerance)
 * plus single-use SHA-256 hashed recovery codes. Pure Java stdlib (zero extra dependencies).
 */
@Service
public class TotpService {

    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final long STEP_SECONDS = 30L;
    private static final int CODE_DIGITS = 6;

    private final SecureRandom secureRandom = new SecureRandom();
    private final Clock clock;

    public TotpService(Clock clock) {
        this.clock = clock;
    }

    public String generateSecret() {
        byte[] bytes = new byte[20]; // 160-bit RFC 4226 recommended secret
        secureRandom.nextBytes(bytes);
        return encodeBase32(bytes);
    }

    public String buildOtpAuthUri(String username, String secret) {
        return "otpauth://totp/VekaletSistemi:" + username
                + "?secret=" + secret
                + "&issuer=VekaletSistemi&algorithm=SHA1&digits=6&period=30";
    }

    public List<String> generateRecoveryCodes(int count) {
        List<String> codes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int part1 = secureRandom.nextInt(10_000);
            int part2 = secureRandom.nextInt(10_000);
            codes.add("%04d-%04d".formatted(part1, part2));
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
        if (base32Secret == null || base32Secret.isBlank() || candidateCode == null) {
            return false;
        }
        String normalized = candidateCode.replaceAll("\\s+", "");
        if (!normalized.matches("\\d{6}")) {
            return false;
        }
        long currentStep = Instant.now(clock).getEpochSecond() / STEP_SECONDS;
        for (long drift = -1; drift <= 1; drift++) {
            String expected = generateCodeForCounter(base32Secret, currentStep + drift);
            if (MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    normalized.getBytes(StandardCharsets.UTF_8))) {
                return true;
            }
        }
        return false;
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
