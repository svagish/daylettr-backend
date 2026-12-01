package com.app.daylettr.client;

/**
 * Thrown when the LLM call fails (transport error, unexpected payload, empty
 * content). Callers decide whether to fall back or surface a 503.
 */
public class LlmException extends RuntimeException {
    public LlmException(String message) {
        super(message);
    }

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }
}
