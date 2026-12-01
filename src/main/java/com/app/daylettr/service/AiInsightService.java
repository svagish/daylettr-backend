package com.app.daylettr.service;

import com.app.daylettr.DTO.FeelingsTodayResponse;
import com.app.daylettr.DTO.MoodResponse;
import com.app.daylettr.DTO.MostInspiringNoteResponse;
import com.app.daylettr.DTO.PositiveVibesResponse;
import com.app.daylettr.DTO.ReframeResponse;
import com.app.daylettr.client.LlmClient;
import com.app.daylettr.client.LlmException;
import com.app.daylettr.config.AiProperties;
import com.app.daylettr.entity.AiDailyInsight;
import com.app.daylettr.entity.Message;
import com.app.daylettr.exception.AiNotAvailableException;
import com.app.daylettr.exception.BadRequestException;
import com.app.daylettr.exception.ResourceNotFoundException;
import com.app.daylettr.repository.AiDailyInsightRepository;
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
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Community-wide AI features, all backed by one {@link LlmClient} (Gemini
 * free tier via its OpenAI-compatible endpoint).
 *
 * <p>Design rules:
 * <ul>
 *   <li>LLM answers that reference notes must be an <b>index</b> (1..N), never
 *       free text, so the model cannot fabricate note content.</li>
 *   <li>Daily insights are cached in {@link AiDailyInsight} — at most one LLM
 *       call per feature per day, which keeps well inside free-tier limits.</li>
 *   <li>Every cached feature has a deterministic fallback so the endpoint keeps
 *       working when AI is disabled or the call fails; the reframe endpoint
 *       has no fallback and returns 503 instead.</li>
 * </ul>
 */
@Service
public class AiInsightService {

    private static final Logger log = LoggerFactory.getLogger(AiInsightService.class);

    private static final String TYPE_INSPIRING = "YESTERDAY_INSPIRING";
    private static final String TYPE_VIBES = "POSITIVE_VIBES";
    private static final String TYPE_MOOD = "MOOD";
    private static final String TYPE_FEELINGS = "FEELINGS_TODAY";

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
    private final AiDailyInsightRepository aiDailyInsightRepository;
    private final LlmClient llmClient;
    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AiInsightService(MessageRepository messageRepository,
                            AiDailyInsightRepository aiDailyInsightRepository,
                            LlmClient llmClient,
                            AiProperties aiProperties) {
        this.messageRepository = messageRepository;
        this.aiDailyInsightRepository = aiDailyInsightRepository;
        this.llmClient = llmClient;
        this.aiProperties = aiProperties;
    }

    // ------------------------------------------------------------ feature 1

    /** Yesterday's most inspiring note; falls back to the highest-rated note. */
    @Transactional(readOnly = true)
    public MostInspiringNoteResponse getMostInspiringNote() {
        LocalDate yesterday = LocalDate.now().minusDays(1);

        MostInspiringNoteResponse cached = cacheGet(TYPE_INSPIRING, yesterday, MostInspiringNoteResponse.class);
        if (cached != null) {
            return cached;
        }

        List<Message> notes = fetchYesterdayNotes();
        if (notes.isEmpty()) {
            throw new ResourceNotFoundException("No notes were shared yesterday.");
        }

        if (aiProperties.isEnabled()) {
            try {
                MostInspiringNoteResponse result = llmPickMostInspiring(notes);
                cachePut(TYPE_INSPIRING, yesterday, result);
                return result;
            } catch (Exception e) {
                log.warn("LLM pick failed, using rating fallback: {}", e.getMessage());
            }
        }
        // Fallback is never cached: when the LLM is enabled a later request
        // should retry it; when disabled the computation is cheap anyway.
        return fallbackMostInspiring(notes);
    }

    // ------------------------------------------------------------ feature 2

    /** A short warm "vibe check" of the community from today's notes. */
    @Transactional(readOnly = true)
    public PositiveVibesResponse getPositiveVibes() {
        LocalDate today = LocalDate.now();

        PositiveVibesResponse cached = cacheGet(TYPE_VIBES, today, PositiveVibesResponse.class);
        if (cached != null) {
            return cached;
        }

        List<String> contents = sampleTodayContents();
        if (aiProperties.isEnabled() && !contents.isEmpty()) {
            try {
                PositiveVibesResponse result = llmPositiveVibes(contents);
                cachePut(TYPE_VIBES, today, result);
                return result;
            } catch (Exception e) {
                log.warn("LLM vibes failed, using fallback: {}", e.getMessage());
            }
        }
        return fallbackVibes(contents);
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
        LocalDate today = LocalDate.now();

        MoodResponse cached = cacheGet(TYPE_MOOD, today, MoodResponse.class);
        if (cached != null) {
            return cached;
        }

        List<String> contents = sampleTodayContents();
        if (aiProperties.isEnabled() && !contents.isEmpty()) {
            try {
                MoodResponse result = llmMood(contents);
                cachePut(TYPE_MOOD, today, result);
                return result;
            } catch (Exception e) {
                log.warn("LLM mood failed, using lexicon fallback: {}", e.getMessage());
            }
        }
        return fallbackMood(contents);
    }

    // ------------------------------------------------------------ feature 5

    /** Distinct feelings shared today; falls back to a lexicon-based scan. */
    @Transactional(readOnly = true)
    public FeelingsTodayResponse getFeelingsToday() {
        LocalDate today = LocalDate.now();

        FeelingsTodayResponse cached = cacheGet(TYPE_FEELINGS, today, FeelingsTodayResponse.class);
        if (cached != null) {
            return cached;
        }

        List<String> contents = sampleTodayContents();
        if (aiProperties.isEnabled() && !contents.isEmpty()) {
            try {
                FeelingsTodayResponse result = llmFeelingsToday(contents);
                cachePut(TYPE_FEELINGS, today, result);
                return result;
            } catch (Exception e) {
                log.warn("LLM feelings failed, using lexicon fallback: {}", e.getMessage());
            }
        }
        return fallbackFeelingsToday(contents);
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

    private FeelingsTodayResponse llmFeelingsToday(List<String> contents) {
        StringBuilder sb = new StringBuilder();
        for (String c : contents) {
            sb.append("- ").append(snippet(c)).append('\n');
        }
        String raw = llmClient.chat(
                "You are an analyst of online community sentiment. Reply with strict JSON only, no other text.",
                "Below are notes shared today by a community of strangers:\n" + sb
                        + "\nList the distinct feelings or emotions expressed in these notes. "
                        + "Use lowercase words or short phrases, no duplicates. Reply with ONLY a JSON object: "
                        + "{\"feelings\": [\"grateful\", \"anxious\", ...]}");

        JsonNode arr = parseJson(raw).path("feelings");
        if (!arr.isArray()) {
            throw new LlmException("LLM feelings was not an array");
        }
        List<String> feelings = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode n : arr) {
            String f = n.stringValue();
            if (f == null || f.isBlank()) {
                continue;
            }
            String norm = f.trim().toLowerCase(Locale.ROOT);
            if (seen.add(norm)) {
                feelings.add(norm);
            }
        }
        if (feelings.isEmpty()) {
            throw new LlmException("LLM returned no feelings");
        }
        return new FeelingsTodayResponse(feelings.size(), feelings, contents.size());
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

    private FeelingsTodayResponse fallbackFeelingsToday(List<String> contents) {
        Set<String> found = new LinkedHashSet<>();
        for (String c : contents) {
            for (String token : c.toLowerCase().split("[^a-z']+")) {
                if (POSITIVE_WORDS.contains(token) || NEGATIVE_WORDS.contains(token)) {
                    found.add(token);
                }
            }
        }
        List<String> feelings = found.stream().sorted().toList();
        return new FeelingsTodayResponse(feelings.size(), feelings, contents.size());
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

    // ------------------------------------------------------------ caching

    private <T> T cacheGet(String type, LocalDate date, Class<T> clazz) {
        try {
            return aiDailyInsightRepository.findByTypeAndInsightDate(type, date)
                    .map(AiDailyInsight::getContent)
                    .map(json -> objectMapper.readValue(json, clazz))
                    .orElse(null);
        } catch (Exception e) {
            log.warn("Failed to read cached insight {}: {}", type, e.getMessage());
            return null;
        }
    }

    private void cachePut(String type, LocalDate date, Object dto) {
        try {
            if (aiDailyInsightRepository.findByTypeAndInsightDate(type, date).isPresent()) {
                return; // already generated today (concurrent request)
            }
            AiDailyInsight row = new AiDailyInsight();
            row.setType(type);
            row.setInsightDate(date);
            row.setContent(objectMapper.writeValueAsString(dto));
            aiDailyInsightRepository.save(row);
        } catch (Exception e) {
            // Unique(type,date) violation on a race is fine — a row exists.
            log.warn("Failed to cache insight {}: {}", type, e.getMessage());
        }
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
}
