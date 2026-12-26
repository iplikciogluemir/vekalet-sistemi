package com.vekalet.config;

import com.vekalet.delegation.GraphServiceUnavailableException;
import jakarta.persistence.OptimisticLockException;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.Clock;
import java.time.Instant;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final Clock clock;

    public GlobalExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ProblemDetail handleResponseStatus(ResponseStatusException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(ex.getStatusCode(), ex.getReason());
        return enrich(detail);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .collect(Collectors.joining("; "));
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, message);
        detail.setTitle("Dogrulama Hatasi");
        return enrich(detail);
    }

    @ExceptionHandler({
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            ConstraintViolationException.class
    })
    public ProblemDetail handleBadRequestParam(Exception ex) {
        String msg = switch (ex) {
            case MethodArgumentTypeMismatchException mm ->
                    "Gecersiz parametre formati: '" + mm.getName() + "'";
            case MissingServletRequestParameterException mp ->
                    "Eksik zorunlu parametre: '" + mp.getParameterName() + "'";
            case ConstraintViolationException cv ->
                    cv.getConstraintViolations().stream()
                            .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                            .collect(Collectors.joining("; "));
            default -> "Gecersiz istek parametresi.";
        };
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, msg);
        detail.setTitle("Gecersiz Parametre");
        return enrich(detail);
    }

    @ExceptionHandler(BadCredentialsException.class)
    public ProblemDetail handleBadCredentials(BadCredentialsException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.getMessage());
        detail.setTitle("Kimlik Dogrulama Hatasi");
        return enrich(detail);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleAccessDenied(AccessDeniedException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.FORBIDDEN, "Bu kaynak veya islem icin yetkiniz bulunmuyor.");
        detail.setTitle("Yetkisiz Erisim");
        return enrich(detail);
    }

    @ExceptionHandler({
            ObjectOptimisticLockingFailureException.class,
            OptimisticLockException.class,
            PessimisticLockingFailureException.class
    })
    public ProblemDetail handleConcurrencyConflict(Exception ex) {
        log.warn("Concurrency conflict [traceId={}]: {}", MDC.get(CorrelationIdFilter.MDC_KEY), ex.getMessage());
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                "Eszamanli guncelleme cakismasi olustu. Lutfen guncel durumu kontrol edip tekrar deneyin."
        );
        detail.setTitle("Eszamanlilik Cakismasi");
        return enrich(detail);
    }

    @ExceptionHandler(GraphServiceUnavailableException.class)
    public ProblemDetail handleGraphUnavailable(GraphServiceUnavailableException ex) {
        log.warn("Graph gateway unavailable [traceId={}]: {}", MDC.get(CorrelationIdFilter.MDC_KEY), ex.getMessage());
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Neo4j graf servisi gecici olarak kullanilamiyor. Yetki kontrolu guvenli (fail-closed) olarak reddedildi."
        );
        detail.setTitle("Servis Kullanilamiyor");
        return enrich(detail);
    }

    @ExceptionHandler(EmailNotificationService.MailDeliveryUnavailableException.class)
    public ProblemDetail handleMailUnavailable(EmailNotificationService.MailDeliveryUnavailableException ex) {
        log.warn("Mail service unavailable [traceId={}]: {}", MDC.get(CorrelationIdFilter.MDC_KEY), ex.getMessage());
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        detail.setTitle("E-posta Servisi Kullanilamiyor");
        return enrich(detail);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ProblemDetail handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.METHOD_NOT_ALLOWED, "Bu endpoint icin '" + ex.getMethod() + "' HTTP metodu desteklenmiyor.");
        detail.setTitle("Metod Desteklenmiyor");
        return enrich(detail);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Istek govdesi gecersiz veya eksik JSON formatinda.");
        detail.setTitle("Gecersiz Istek Govdesi");
        return enrich(detail);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ProblemDetail handleNotFound(NoResourceFoundException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.NOT_FOUND, "Istenen kaynak bulunamadi.");
        detail.setTitle("Kaynak Bulunamadi");
        return enrich(detail);
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("Unhandled server error [traceId={}]", MDC.get(CorrelationIdFilter.MDC_KEY), ex);
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "Beklenmeyen bir sistem hatasi olustu.");
        detail.setTitle("Sunucu Hatasi");
        return enrich(detail);
    }

    private ProblemDetail enrich(ProblemDetail detail) {
        detail.setProperty("timestamp", Instant.now(clock).toString());
        String traceId = MDC.get(CorrelationIdFilter.MDC_KEY);
        if (traceId != null && !traceId.isBlank()) {
            detail.setProperty("traceId", traceId);
        }
        return detail;
    }
}
