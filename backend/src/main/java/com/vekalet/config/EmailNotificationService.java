package com.vekalet.config;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Sends transactional security emails (e.g. password reset links) asynchronously via SMTP
 * outside any database transaction, with strict SMTP timeouts configured in application.properties.
 * Async dispatch also prevents account enumeration via differential SMTP error status codes.
 */
@Service
public class EmailNotificationService {

    private static final Logger log = LoggerFactory.getLogger(EmailNotificationService.class);

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final MeterRegistry meterRegistry;
    private final boolean enabled;
    private final String smtpHost;
    private final String fromAddress;
    private final String publicBaseUrl;
    private final ExecutorService mailExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public EmailNotificationService(
            ObjectProvider<JavaMailSender> mailSenderProvider,
            MeterRegistry meterRegistry,
            @Value("${app.mail.enabled:false}") boolean enabled,
            @Value("${spring.mail.host:}") String smtpHost,
            @Value("${app.mail.from:noreply@vekalet.local}") String fromAddress,
            @Value("${app.mail.public-base-url:http://localhost:4200}") String publicBaseUrl
    ) {
        this.mailSenderProvider = mailSenderProvider;
        this.meterRegistry = meterRegistry;
        this.enabled = enabled;
        this.smtpHost = smtpHost;
        this.fromAddress = fromAddress;
        this.publicBaseUrl = publicBaseUrl;
    }

    public boolean isEnabled() {
        return enabled && smtpHost != null && !smtpHost.isBlank() && mailSenderProvider.getIfAvailable() != null;
    }

    /**
     * Dispatches password reset email asynchronously outside DB transactions so slow/failing
     * SMTP servers never hold DB connections and never leak account existence via HTTP status codes.
     */
    public void sendPasswordResetEmailAsync(String recipientEmail, String username, String rawResetToken) {
        mailExecutor.submit(() -> {
            try {
                sendPasswordResetEmail(recipientEmail, username, rawResetToken);
                meterRegistry.counter("vekalet.mail.dispatch", "type", "password_reset", "outcome", "success").increment();
            } catch (Exception ex) {
                meterRegistry.counter("vekalet.mail.dispatch", "type", "password_reset", "outcome", "failure").increment();
                log.error("Async password reset email delivery failed for user={}: {}", username, ex.getMessage());
            }
        });
    }

    public void sendPasswordResetEmail(String recipientEmail, String username, String rawResetToken) {
        JavaMailSender sender = mailSenderProvider.getIfAvailable();
        if (!isEnabled() || sender == null) {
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
            throw new MailDeliveryUnavailableException("Sifre sifirlama e-postasi gonderilemedi.", ex);
        }
    }

    @PreDestroy
    public void shutdown() {
        mailExecutor.shutdown();
        try {
            mailExecutor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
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
