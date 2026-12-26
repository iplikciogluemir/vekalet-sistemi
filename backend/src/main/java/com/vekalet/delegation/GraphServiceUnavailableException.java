package com.vekalet.delegation;

/**
 * Raised exclusively when the Neo4j graph gateway is unavailable so GlobalExceptionHandler
 * maps only real graph outages to HTTP 503 (never generic IllegalStateException bugs).
 */
public class GraphServiceUnavailableException extends RuntimeException {
    public GraphServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
