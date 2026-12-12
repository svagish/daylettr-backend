package com.app.daylettr.client;

/**
 * Thrown when the LLM provider rejects the request due to rate limiting or
 * quota exhaustion (HTTP 429, or quota-exceeded error bodies). Callers should
 * treat this as transient: log and serve the deterministic fallback.
 */
public class LlmRateLimitException extends LlmException {
    public LlmRateLimitException(String message) {
        super(message);
    }

    public LlmRateLimitException(String message, Throwable cause) {
        super(message, cause);
    }
}
