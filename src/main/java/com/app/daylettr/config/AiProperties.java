package com.app.daylettr.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI/LLM configuration (bound from "ai.*" in application.properties).
 * The API key is read from the git-ignored .env file, same pattern as DB credentials.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ai")
public class AiProperties {
    /** Master switch: when false, every AI feature uses its deterministic fallback. */
    private boolean enabled = false;
    private String apiKey;
    /** OpenAI-compatible endpoint (Gemini free tier by default). */
    private String baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai";
    private String model = "gemini-3.1-flash-lite";
    private long timeoutMs = 20000;
}
