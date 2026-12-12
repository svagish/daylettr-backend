
package com.app.daylettr.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * AI feature requested but unavailable (AI disabled or upstream LLM failed).
 * Mapped to 503 by the global exception handler.
 */
@ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
public class AiNotAvailableException extends RuntimeException {
    public AiNotAvailableException(String message) {
        super(message);
    }
}
