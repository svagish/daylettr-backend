package com.app.daylettr.controller;

import com.app.daylettr.DTO.FeelingsTodayResponse;
import com.app.daylettr.DTO.MoodResponse;
import com.app.daylettr.DTO.MostInspiringNoteResponse;
import com.app.daylettr.DTO.PositiveVibesResponse;
import com.app.daylettr.DTO.ReframeResponse;
import com.app.daylettr.service.AiInsightService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/**
 * AI-powered community endpoints. Public (no X-Visitor-Id required) because
 * all four features are community-wide, like /message/yesterday.
 */
@RestController
@RequestMapping("/api/ai")
public class AiInsightController {

    @Autowired
    private AiInsightService aiInsightService;

    /** Yesterday's most inspiring note (cached daily; rating-based fallback). */
    @GetMapping("/yesterday-most-inspiring")
    public ResponseEntity<MostInspiringNoteResponse> getMostInspiringNote() {
        return ResponseEntity.ok(aiInsightService.getMostInspiringNote());
    }

    /** A short warm vibe-check of today's community (cached daily). */
    @GetMapping("/positive-vibes")
    public ResponseEntity<PositiveVibesResponse> getPositiveVibes() {
        return ResponseEntity.ok(aiInsightService.getPositiveVibes());
    }

    /** Reframes one note's negative phrasing into positive terms. */
    @PostMapping("/reframe/{messageId}")
    public ResponseEntity<ReframeResponse> reframeNote(@PathVariable UUID messageId) {
        return ResponseEntity.ok(aiInsightService.reframeNote(messageId));
    }

    /** The internet's mood today (cached daily; lexicon fallback). */
    @GetMapping("/mood")
    public ResponseEntity<MoodResponse> getMood() {
        return ResponseEntity.ok(aiInsightService.getMood());
    }

    /** Distinct feelings shared today (cached daily; lexicon fallback). */
    @GetMapping("/feelings-today")
    public ResponseEntity<FeelingsTodayResponse> getFeelingsToday() {
        return ResponseEntity.ok(aiInsightService.getFeelingsToday());
    }
}
