package com.app.daylettr.service;

import com.app.daylettr.DTO.FeelingsTodayResponse;
import com.app.daylettr.DTO.MoodResponse;
import com.app.daylettr.DTO.MostInspiringNoteResponse;
import com.app.daylettr.DTO.PositiveVibesResponse;
import com.app.daylettr.DTO.ReframeResponse;
import com.app.daylettr.client.LlmClient;
import com.app.daylettr.client.LlmException;
import com.app.daylettr.client.LlmRateLimitException;
import com.app.daylettr.config.AiProperties;
import com.app.daylettr.entity.Message;
import com.app.daylettr.exception.AiNotAvailableException;
import com.app.daylettr.exception.BadRequestException;
import com.app.daylettr.exception.ResourceNotFoundException;
import com.app.daylettr.repository.MessageFeelingRepository;
import com.app.daylettr.repository.MessageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Community-wide AI features, all backed by one {@link LlmClient} (Gemini
 * free tier via its OpenAI-compatible endpoint).
 *
 * <p>Design rules:
 * <ul>
 *   <li>LLM answers that reference notes must be an <b>index</b> (1..N), never
 *       free text, so the model cannot fabricate note content.</li>
 *   <li>Community stats are frozen per calendar day: the first computation
 *       of the day (LLM or its fallback) is what everyone gets for the rest
 *       of that day — one value and one LLM call per feature per day,
 *       identical for every user and every reload. Exception: feelings-today
 *       is a live count, recomputed on every request (deterministic lexicon
 *       scan, no LLM call).</li>
 *   <li>Every cached feature has a deterministic fallback so the endpoint keeps
 *       working when AI is disabled or the call fails; the reframe endpoint
 *       has no fallback and returns 503 instead.</li>
 * </ul>
 */
@Service
public class AiInsightService {

    private static final Logger log = LoggerFactory.getLogger(AiInsightService.class);

    private static final int SAMPLE_SIZE = 50;
    private static final int CONTENT_SNIPPET_CHARS = 500;
    private static final int REFRAME_MAX_CHARS = 500;

    private static final Set<String> POSITIVE_WORDS = Set.of(
            "amazing", "awesome", "beautiful", "blessed", "brave", "bright", "calm",
            "cheerful", "confident", "determined", "eager", "energized", "excited",
            "free", "grateful", "great", "happy", "healing", "hopeful", "inspired",
            "inspiring", "joy", "joyful", "kind", "loved", "love", "lovely",
            "motivated", "peaceful", "positive", "powerful", "proud", "relieved",
            "serene", "strong", "thankful", "thrilled", "uplifting", "wonderful");

    private static final Set<String> NEGATIVE_WORDS = Set.of(
            "angry", "anxious", "awful", "bitter", "bored", "broken", "cruel",
            "dark", "depressed", "despairing", "disappointed", "disgusted",
            "drained", "exhausted", "fearful", "frustrated", "helpless",
            "hopeless", "hurt", "hurtful", "isolated", "lonely", "miserable",
            "nervous", "numb", "painful", "regretful", "sad", "scared", "sick",
            "stressed", "struggling", "suffering", "tired", "troubled",
            "unhappy", "upset");

    private final MessageRepository messageRepository;
    private final MessageFeelingRepository feelingRepository;
    private final LlmClient llmClient;
    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** Per-feature frozen value for the current calendar day. */
    private final Map<String, CachedValue> dailyCache = new ConcurrentHashMap<>();
    /** Per-feature single-flight lock: concurrent first-of-day requests share one computation. */
    private final Map<String, Object> cacheLocks = new ConcurrentHashMap<>();

    public AiInsightService(MessageRepository messageRepository,
                            MessageFeelingRepository feelingRepository,
                            LlmClient llmClient,
                            AiProperties aiProperties) {
        this.messageRepository = messageRepository;
        this.feelingRepository = feelingRepository;
        this.llmClient = llmClient;
        this.aiProperties = aiProperties;
    }

    /**
     * Runs the live LLM call; on failure (rate limit, timeout, bad payload)
     * logs the reason and returns null so the caller serves its deterministic
     * fallback. Rate limits get a distinct log line for observability.
     */
    private <T> T aiLlm(String feature, java.util.function.Supplier<T> call) {
        if (!aiProperties.isEnabled()) {
            return null;
        }
        try {
            return call.get();
        } catch (LlmRateLimitException e) {
            log.warn("Gemini rate limit hit on '{}', serving fallback: {}", feature, e.getMessage());
            return null;
        } catch (Exception e) {
            log.warn("LLM call failed on '{}', serving fallback: {}", feature, e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------ feature 1

    /** Yesterday's most inspiring note; falls back to the highest-rated note. */
    @Transactional(readOnly = true)
    public MostInspiringNoteResponse getMostInspiringNote() {
        return daily("most-inspiring", this::computeMostInspiringNote);
    }

    /** Computation for "most-inspiring": throws 404 when yesterday had no notes. */
    private MostInspiringNoteResponse computeMostInspiringNote() {
        List<Message> notes = fetchYesterdayNotes();
        if (notes.isEmpty()) {
            throw new ResourceNotFoundException("No notes were shared yesterday.");
        }

        MostInspiringNoteResponse result = aiLlm("most-inspiring",
                () -> llmPickMostInspiring(notes));
        return result != null ? result : fallbackMostInspiring(notes);
    }

    // ------------------------------------------------------------ feature 2

    /** A short warm "vibe check" of the community from today's notes. */
    @Transactional(readOnly = true)
    public PositiveVibesResponse getPositiveVibes() {
        return daily("positive-vibes", this::computePositiveVibes);
    }

    private PositiveVibesResponse computePositiveVibes() {
        List<String> contents = sampleTodayContents();
        PositiveVibesResponse result = !contents.isEmpty()
                ? aiLlm("positive-vibes", () -> llmPositiveVibes(contents))
                : null;
        return result != null ? result : fallbackVibes(contents);
    }

    // ------------------------------------------------------------ feature 3

    /**
     * Reframes a note's negative phrasing into positive terms.
     * No fallback: 503 when AI is unavailable.
     */
    @Transactional(readOnly = true)
    public ReframeResponse reframeNote(UUID messageId) {
        Message msg = messageRepository.findById(messageId)
                .orElseThrow(() -> new ResourceNotFoundException("Note not found"));
        if (!aiProperties.isEnabled()) {
            throw new AiNotAvailableException("AI reframing is not configured.");
        }

        String content = msg.getContent() == null ? "" : msg.getContent().trim();
        if (content.isEmpty()) {
            throw new BadRequestException("Note has no content to reframe.");
        }

        String raw;
        try {
            raw = llmClient.chat(
                    "You are an empathetic rewriter. You turn negatively worded thoughts into positively worded ones while preserving the original meaning. Keep the result under 280 characters. Reply with the reframed text only, no preamble.",
                    "Reframe this note in positive terms, keeping its meaning:\n\"" + content + "\"");
        } catch (LlmException e) {
            throw new AiNotAvailableException("Reframing is temporarily unavailable.");
        }

        String reframed = raw.trim();
        // Defensive unwrap: some models answer with a JSON-quoted string.
        if (reframed.length() > 1 && reframed.startsWith("\"") && reframed.endsWith("\"")) {
            try {
                reframed = objectMapper.readValue(reframed, String.class);
            } catch (Exception ignored) {
                // not a JSON string after all — keep raw text
            }
        }
        if (reframed.length() > REFRAME_MAX_CHARS) {
            reframed = reframed.substring(0, REFRAME_MAX_CHARS - 1).trim() + "…";
        }
        if (reframed.isEmpty()) {
            throw new AiNotAvailableException("Reframing returned an empty result.");
        }
        return new ReframeResponse(msg.getContent(), reframed);
    }

    // ------------------------------------------------------------ feature 4

    /** The internet's mood today; falls back to a sentiment-lexicon ratio. */
    @Transactional(readOnly = true)
    public MoodResponse getMood() {
        return daily("mood", this::computeMood);
    }

    private MoodResponse computeMood() {
        List<String> contents = sampleTodayContents();
        MoodResponse result = !contents.isEmpty()
                ? aiLlm("mood", () -> llmMood(contents))
                : null;
        return result != null ? result : fallbackMood(contents);
    }

    // ------------------------------------------------------------ feature 5

    /**
     * Distinct feelings shared today. Live on every request — it is a count
     * and must reflect notes posted today by anyone, so it skips the daily
     * cache entirely. Frequency-ordered over the rows the batch job stored,
     * plus a templated one-line gist: no LLM call on the request path. Until
     * the first batch of the day has landed (no stored rows yet), falls back
     * to the deterministic lexicon scan.
     */
    @Transactional(readOnly = true)
    public FeelingsTodayResponse getFeelingsToday() {
        LocalDateTime start = LocalDate.now().atStartOfDay();
        List<Object[]> counts = new ArrayList<>(feelingRepository.findFeelingCountsSince(start));
        if (counts.isEmpty()) {
            return lexiconFeelingsToday(sampleTodayContents());
        }
        // Most-occurring feeling first; alphabetical tie-break keeps it deterministic.
        counts.sort(Comparator
                .comparingLong((Object[] r) -> (Long) r[1]).reversed()
                .thenComparing(r -> (String) r[0]));
        List<String> feelings = counts.stream().map(r -> (String) r[0]).toList();
        int notesAnalyzed = (int) feelingRepository.countDistinctMessagesWithFeelingsSince(start);
        Map<String, Long> sentiment = sentimentMixSince(start);
        return new FeelingsTodayResponse(
                feelings.size(), feelings, notesAnalyzed, buildGist(feelings, sentiment));
    }

    /** Positive/neutral/negative mix of analyzed notes since {@code start}. */
    private Map<String, Long> sentimentMixSince(LocalDateTime start) {
        Map<String, Long> mix = new HashMap<>();
        for (Object[] row : messageRepository.findSentimentCountsSince(start)) {
            mix.put((String) row[0], (Long) row[1]);
        }
        return mix;
    }

    /**
     * One short templated sentence over the day's feelings: the top three most
     * occurring feelings, framed by the day's sentiment mix. Deterministic —
     * no LLM call on the request path.
     */
    private String buildGist(List<String> orderedFeelings, Map<String, Long> sentiment) {
        String top = andPhrase(orderedFeelings.subList(0, Math.min(3, orderedFeelings.size())));
        long positive = sentiment.getOrDefault("positive", 0L);
        long negative = sentiment.getOrDefault("negative", 0L);
        String lead = negative > positive
                ? "A heavier day for the community — " + top
                : "The community is feeling " + top;
        return lead + " today.";
    }

    /** ["a","b","c"] -> "a, b and c"; ["a","b"] -> "a and b"; ["a"] -> "a". */
    private String andPhrase(List<String> words) {
        if (words.size() == 1) return words.get(0);
        return String.join(", ", words.subList(0, words.size() - 1))
                + " and " + words.get(words.size() - 1);
    }

    // ------------------------------------------------------------ LLM paths

    private MostInspiringNoteResponse llmPickMostInspiring(List<Message> notes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < notes.size(); i++) {
            sb.append(i + 1).append(". ").append(snippet(notes.get(i).getContent())).append('\n');
        }
        String raw = llmClient.chat(
                "You are a helpful assistant that picks the single most inspiring note from a numbered list. Reply with strict JSON only, no other text.",
                "Below are the notes shared yesterday by the community, numbered:\n\n" + sb
                        + "\nPick the single most inspiring note. Reply with ONLY a JSON object: "
                        + "{\"index\": <number>, \"reason\": \"<one short sentence>\"}");

        JsonNode root = parseJson(raw);
        int idx = root.path("index").intValue(-1) - 1;
        if (idx < 0 || idx >= notes.size()) {
            throw new LlmException("LLM returned index out of range: " + idx);
        }
        Message note = notes.get(idx);
        String reason = root.path("reason").stringValue();
        String finalReason = (reason == null || reason.isBlank()) ? "Community pick of the day." : reason;
        return new MostInspiringNoteResponse(
                note.getId(), note.getContent(), finalReason,
                note.getRatingSum(), note.getRatingCount());
    }

    private PositiveVibesResponse llmPositiveVibes(List<String> contents) {
        StringBuilder sb = new StringBuilder();
        for (String c : contents) {
            sb.append("- ").append(snippet(c)).append('\n');
        }
        String raw = llmClient.chat(
                "You are a warm community mood-checker. Reply with strict JSON only, no other text.",
                "Below are notes shared today by a community of strangers:\n" + sb
                        + "\nIn 1-3 short, warm sentences, describe the overall vibe of the community today. "
                        + "Be genuine, not saccharine. Reply with ONLY a JSON object: "
                        + "{\"message\": \"...\", \"vibeLevel\": <integer 1-5>}");

        JsonNode root = parseJson(raw);
        String message = root.path("message").stringValue();
        if (message == null || message.isBlank()) {
            throw new LlmException("Blank vibe message");
        }
        int level = clamp(root.path("vibeLevel").intValue(3), 1, 5);
        return new PositiveVibesResponse(message, level);
    }

    private MoodResponse llmMood(List<String> contents) {
        StringBuilder sb = new StringBuilder();
        for (String c : contents) {
            sb.append("- ").append(snippet(c)).append('\n');
        }
        String raw = llmClient.chat(
                "You are an analyst of online community sentiment. Reply with strict JSON only, no other text.",
                "Below are notes shared today by a community of strangers:\n" + sb
                        + "\nSummarize the overall mood of the internet today. Reply with ONLY a JSON object: "
                        + "{\"moodLabel\": \"<one or two words>\", \"summary\": \"<one or two sentences>\", "
                        + "\"positivityScore\": <integer 0-100>}");

        JsonNode root = parseJson(raw);
        String label = root.path("moodLabel").stringValue();
        String summary = root.path("summary").stringValue();
        if (label == null || label.isBlank()) {
            throw new LlmException("Blank mood label");
        }
        if (summary == null || summary.isBlank()) {
            summary = "Based on today's notes.";
        }
        int score = clamp(root.path("positivityScore").intValue(50), 0, 100);
        return new MoodResponse(label, summary, score, contents.size());
    }

    // ------------------------------------------------------------ fallbacks

    private MostInspiringNoteResponse fallbackMostInspiring(List<Message> notes) {
        Message best = null;
        double bestAvg = -1;
        for (Message m : notes) {
            if (m.getRatingCount() <= 0) {
                continue;
            }
            double avg = (double) m.getRatingSum() / m.getRatingCount();
            if (avg > bestAvg) {
                best = m;
                bestAvg = avg;
            }
        }
        if (best == null) {
            best = notes.get(notes.size() - 1); // nothing rated yet: latest note
            return new MostInspiringNoteResponse(
                    best.getId(), best.getContent(),
                    "Top note of yesterday — no ratings yet.",
                    0, 0);
        }
        return new MostInspiringNoteResponse(
                best.getId(), best.getContent(),
                "Top-rated by the community yesterday.",
                best.getRatingSum(), best.getRatingCount());
    }

    private PositiveVibesResponse fallbackVibes(List<String> contents) {
        long words = contents.stream()
                .flatMap(c -> Arrays.stream(c.split("\\s+")))
                .count();
        int level = switch ((int) words) {
            case 0 -> 2;
            default -> words < 50 ? 3 : words < 150 ? 4 : 5;
        };
        String message = words == 0
                ? "A quiet day so far — the page is blank, and that's a kind of calm."
                : "The community shared " + words + " words today. Showing up is the good part.";
        return new PositiveVibesResponse(message, level);
    }

    private MoodResponse fallbackMood(List<String> contents) {
        int analyzed = contents.size();
        if (contents.isEmpty()) {
            return new MoodResponse("Quiet", "No notes shared yet today.", 55, 0);
        }
        int score = positivityScore(contents);
        return new MoodResponse(labelForScore(score),
                "Based on today's notes, the community feels " + labelForScore(score).toLowerCase() + ".",
                score, analyzed);
    }

    private FeelingsTodayResponse lexiconFeelingsToday(List<String> contents) {
        Map<String, Long> counts = new HashMap<>();
        for (String c : contents) {
            for (String token : c.toLowerCase().split("[^a-z']+")) {
                if (POSITIVE_WORDS.contains(token) || NEGATIVE_WORDS.contains(token)) {
                    counts.merge(token, 1L, Long::sum);
                }
            }
        }
        List<String> feelings = counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey)
                .toList();
        String gist;
        if (feelings.isEmpty()) {
            gist = "No feelings captured yet today.";
        } else {
            int score = positivityScore(contents);
            String top = andPhrase(feelings.subList(0, Math.min(3, feelings.size())));
            String lead = score < 40
                    ? "A heavier day for the community — " + top
                    : "The community is feeling " + top;
            gist = lead + " today.";
        }
        return new FeelingsTodayResponse(feelings.size(), feelings, contents.size(), gist);
    }

    static int positivityScore(List<String> contents) {
        int pos = 0;
        int neg = 0;
        for (String c : contents) {
            for (String token : c.toLowerCase().split("[^a-z']+")) {
                if (POSITIVE_WORDS.contains(token)) {
                    pos++;
                } else if (NEGATIVE_WORDS.contains(token)) {
                    neg++;
                }
            }
        }
        if (pos == 0 && neg == 0) {
            return 55; // neutral when no signal
        }
        return (int) Math.round(100.0 * pos / (pos + neg));
    }

    static String labelForScore(int score) {
        if (score >= 75) return "Radiant";
        if (score >= 55) return "Warm";
        if (score >= 40) return "Mixed";
        if (score >= 25) return "Gloomy";
        return "Heavy";
    }

    // ------------------------------------------------------------ data access

    private List<Message> fetchYesterdayNotes() {
        LocalDate yesterday = LocalDate.now().minusDays(1);
        LocalDateTime start = yesterday.atStartOfDay();
        LocalDateTime end = yesterday.atTime(LocalTime.MAX);
        return messageRepository.findByCreatedAtBetweenOrderByCreatedAt(start, end);
    }

    /**
     * Today's note contents, capped for prompt-size safety. Oldest-first
     * (repository order) — a stable sample, fine for sentiment purposes.
     */
    private List<String> sampleTodayContents() {
        return messageRepository.findTodayContents(LocalDate.now().atStartOfDay())
                .stream()
                .filter(c -> c != null && !c.isBlank())
                .map(String::trim)
                .limit(SAMPLE_SIZE)
                .toList();
    }

    // ------------------------------------------------------------ parsing utils

    private JsonNode parseJson(String raw) {
        try {
            return objectMapper.readTree(stripJsonFences(raw));
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException("Unparseable LLM JSON: " + e.getMessage(), e);
        }
    }

    private static String stripJsonFences(String raw) {
        String s = raw.trim();
        if (s.startsWith("```")) {
            int start = s.indexOf('\n');
            int end = s.lastIndexOf("```");
            if (start >= 0 && end > start) {
                s = s.substring(start + 1, end).trim();
            }
        }
        return s;
    }

    private static String snippet(String content) {
        if (content == null) {
            return "";
        }
        String c = content.trim();
        return c.length() <= CONTENT_SNIPPET_CHARS ? c : c.substring(0, CONTENT_SNIPPET_CHARS - 1) + "…";
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    // ------------------------------------------------------------ daily cache

    /**
     * Serves a community-wide value frozen per calendar day.
     *
     * <p>First computation of the day (LLM or its fallback) is stored under the
     * current {@code LocalDate} and reused until midnight, so every user and
     * every reload gets the identical value — and exactly one LLM call per
     * feature per day. Concurrent first-of-day requests share one computation
     * via a per-feature lock. Errors are never cached: a failing day
     * re-tries on the next request, and a 404 (no notes) re-checks on every
     * request until notes exist.
     */
    @SuppressWarnings("unchecked")
    private <T> T daily(String feature, Supplier<T> computer) {
        LocalDate today = LocalDate.now();

        CachedValue hit = dailyCache.get(feature);
        if (hit != null && hit.date().equals(today)) {
            return (T) hit.value();
        }

        Object lock = cacheLocks.computeIfAbsent(feature, k -> new Object());
        synchronized (lock) {
            hit = dailyCache.get(feature);
            if (hit != null && hit.date().equals(today)) {
                return (T) hit.value();
            }
            T computed = computer.get();
            dailyCache.put(feature, new CachedValue(today, computed));
            return computed;
        }
    }

    /** One frozen value for the calendar day it was computed on. */
    private record CachedValue(LocalDate date, Object value) {
    }
}
