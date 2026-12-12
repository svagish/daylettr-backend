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

/**
 * Minimal OpenAI-protocol chat client (works against Gemini's OpenAI-compatible
 * endpoint). Deliberately narrow: one chat() method, no streaming, no history.
 */
@Component
public class LlmClient {

    private final RestClient restClient;
    private final AiProperties props;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public LlmClient(RestClient aiRestClient, AiProperties props) {
        this.restClient = aiRestClient;
        this.props = props;
    }

    /**
     * Single-turn chat.
     *
     * @return the assistant content from choices[0].message.content
     * @throws LlmRateLimitException on HTTP 429 / quota-exceeded responses
     * @throws LlmException on transport errors, unexpected payloads or blank content
     */
    public String chat(String systemPrompt, String userPrompt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.getModel());
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        ));

        String raw;
        try {
            raw = restClient.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + props.getApiKey())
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
        if (raw == null || raw.isBlank()) {
            throw new LlmException("Empty LLM response");
        }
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
