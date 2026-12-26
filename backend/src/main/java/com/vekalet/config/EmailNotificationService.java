package com.vekalet.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Sends transactional security emails (e.g. password reset links) via SMTP when enabled.
 * Never claims an email was sent if mail delivery is disabled or fails.
 */
@Service
public class EmailNotificationService {

    private static final Logger log = LoggerFactory.getLogger(EmailNotificationService.class);

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final boolean enabled;
    private final String smtpHost;
    private final String fromAddress;
    private final String publicBaseUrl;

    public EmailNotificationService(
            ObjectProvider<JavaMailSender> mailSenderProvider,
            @Value("${app.mail.enabled:false}") boolean enabled,
            @Value("${spring.mail.host:}") String smtpHost,
            @Value("${app.mail.from:noreply@vekalet.local}") String fromAddress,
            @Value("${app.mail.public-base-url:http://localhost:4200}") String publicBaseUrl
    ) {
        this.mailSenderProvider = mailSenderProvider;
        this.enabled = enabled;
        this.smtpHost = smtpHost;
        this.fromAddress = fromAddress;
        this.publicBaseUrl = publicBaseUrl;
    }

    public boolean isEnabled() {
        return enabled && smtpHost != null && !smtpHost.isBlank() && mailSenderProvider.getIfAvailable() != null;
    }

    public void sendPasswordResetEmail(String recipientEmail, String username, String rawResetToken) {
        JavaMailSender sender = mailSenderProvider.getIfAvailable();
        if (!enabled || sender == null) {
            throw new MailDeliveryUnavailableException("E-posta gonderim servisi yapilandirilmamis.");
        }
        String encodedToken = URLEncoder.encode(rawResetToken, StandardCharsets.UTF_8);
        String resetLink = publicBaseUrl.replaceAll("/+$", "") + "/?resetToken=" + encodedToken;

        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(fromAddress);
        message.setTo(recipientEmail);
        message.setSubject("Vekalet Sistemi - Sifre Sifirlama Talebi");
        message.setText(
                "Merhaba " + username + ",\n\n"
                        + "Hesabiniz icin bir sifre sifirlama talebi alindi.\n"
                        + "30 dakika gecerli sifirlama baglantiniz:\n"
                        + resetLink + "\n\n"
                        + "Bu talebi siz olusturmadiysaniz bu e-postayi dikkate almayiniz.\n"
        );
        try {
            sender.send(message);
            log.info("Password reset email dispatched to user={}", username);
        } catch (Exception ex) {
            log.error("Failed to dispatch password reset email for user={}: {}", username, ex.getMessage());
            throw new MailDeliveryUnavailableException("Sifre sifirlama e-postasi gonderilemedi.", ex);
        }
    }

    public static class MailDeliveryUnavailableException extends RuntimeException {
        public MailDeliveryUnavailableException(String message) {
            super(message);
        }

        public MailDeliveryUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
