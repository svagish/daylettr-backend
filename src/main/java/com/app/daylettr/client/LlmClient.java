package com.app.daylettr.client;

import com.app.daylettr.config.AiProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal OpenAI-protocol chat client (works against Gemini's OpenAI-compatible
 * endpoint). Deliberately narrow: one chat() method, no streaming, no history.
 *
 * <p>Runs a pool of API keys (Gemini free tier, separate Google accounts) in
 * round robin so each key's daily quota drains at ~1/N speed. On a rate limit
 * (HTTP 429 / quota message) it fails over to the next key in the pool and
 * only reports {@link LlmRateLimitException} when every key is exhausted.
 */
@Component
public class LlmClient {

    private final RestClient restClient;
    private final AiProperties props;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /** Configured keys with blanks stripped; round robin over this list. */
    private final List<String> keys;
    /** Round-robin cursor so load is shared evenly across the key pool. */
    private final AtomicInteger cursor = new AtomicInteger();

    public LlmClient(RestClient aiRestClient, AiProperties props) {
        this.restClient = aiRestClient;
        this.props = props;
        this.keys = props.getApiKeys().stream()
                .filter(k -> k != null && !k.isBlank())
                .toList();
    }

    /**
     * Single-turn chat, tried against the key pool in round robin.
     *
     * @return the assistant content from choices[0].message.content
     * @throws LlmRateLimitException only when every key in the pool is rate limited
     * @throws LlmException on transport errors, unexpected payloads or blank content
     */
    public String chat(String systemPrompt, String userPrompt) {
        if (keys.isEmpty()) {
            throw new LlmException("No API keys configured");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.getModel());
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        ));

        int n = keys.size();
        int start = Math.floorMod(cursor.getAndIncrement(), n);
        LlmRateLimitException lastLimit = null;
        for (int i = 0; i < n; i++) {
            String key = keys.get((start + i) % n);
            try {
                String raw = doPost(key, body);
                if (raw == null || raw.isBlank()) {
                    throw new LlmException("Empty LLM response");
                }
                return parseContent(raw);
            } catch (LlmRateLimitException e) {
                // This key is out of quota — try the next one in the pool.
                lastLimit = e;
            }
        }
        // Every key hit its quota.
        throw lastLimit;
    }

    private String doPost(String apiKey, Map<String, Object> body) {
        try {
            return restClient.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String responseBody = e.getResponseBodyAsString();
            if (status == 429 || isQuotaMessage(responseBody)) {
                throw new LlmRateLimitException(
                        "LLM rate limit exceeded (HTTP " + status + "): " + snippet(responseBody), e);
            }
            throw new LlmException(
                    "LLM API error HTTP " + status + ": " + snippet(responseBody), e);
        } catch (ResourceAccessException e) {
            throw new LlmException("LLM request timed out or connection failed", e);
        } catch (RuntimeException e) {
            throw new LlmException("LLM request failed", e);
        }
    }

    private String parseContent(String raw) {
        try {
            JsonNode contentNode = objectMapper
                    .readTree(raw)
                    .path("choices").path(0).path("message").path("content");
            String content = contentNode.stringValue();
            if (content == null || content.isBlank()) {
                throw new LlmException("Blank LLM content");
            }
            return content;
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException("Failed to parse LLM response", e);
        }
    }

    /** Quota/rate-limit error bodies that arrive without a 429 status. */
    private static boolean isQuotaMessage(String body) {
        if (body == null) {
            return false;
        }
        String b = body.toLowerCase(Locale.ROOT);
        return b.contains("resource_exhausted")
                || b.contains("quota")
                || b.contains("rate limit")
                || b.contains("rate_limit");
    }

    private static String snippet(String s) {
        if (s == null || s.isBlank()) {
            return "(no body)";
        }
        String t = s.trim();
        return t.length() <= 300 ? t : t.substring(0, 300);
    }
}
