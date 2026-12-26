package com.app.daylettr.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * AI/LLM configuration (bound from "ai.*" in application.properties).
 * The API keys are read from the git-ignored .env file, same pattern as
 * DB credentials. Multiple keys are pooled: one per free-tier Google
 * account, divided round robin so each key's daily quota drains evenly.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ai")
public class AiProperties {
    /** Master switch: when false, every AI feature uses its deterministic fallback. */
    private boolean enabled = false;
    /** Pooled API keys (round robin; 429 failover across the pool). */
    private List<String> apiKeys = new ArrayList<>();
    /** OpenAI-compatible endpoint (Gemini free tier by default). */
    private String baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai";
    private String model = "gemini-3.1-flash-lite";
    private long timeoutMs = 20000;

    /** Feelings-analysis batch job settings (ai.feelings.*). */
    private Feelings feelings = new Feelings();

    @Getter
    @Setter
    public static class Feelings {
        /** Notes per LLM call. */
        private int batchSize = 40;
        /** Max LLM calls per scheduled run (bounds quota burn per run). */
        private int maxBatchesPerRun = 10;
        /** Backfill window: notes older than this are never analyzed. */
        private int backfillDays = 30;
    }
}
