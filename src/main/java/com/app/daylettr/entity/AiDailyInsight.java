package com.app.daylettr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Daily cache for community-wide AI insights. Each insight type is generated
 * at most once per day; later requests that day serve this row instead of
 * calling the LLM (protects the free-tier rate limit).
 */
@AllArgsConstructor
@NoArgsConstructor
@Getter
@Setter
@Entity
@Table(name = "ai_daily_insight",
        uniqueConstraints = @UniqueConstraint(columnNames = {"type", "insight_date"}))
public class AiDailyInsight {
    @GeneratedValue
    @Column(name = "id")
    @Id
    private UUID id;

    @Column(name = "type", nullable = false)
    private String type;

    @Column(name = "insight_date", nullable = false)
    private LocalDate insightDate;

    /** JSON blob of the full response DTO. */
    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "generated_at")
    private LocalDateTime generatedAt;

    @PrePersist
    public void onCreate() {
        this.generatedAt = LocalDateTime.now();
    }
}
