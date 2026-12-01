package com.app.daylettr.repository;

import com.app.daylettr.entity.AiDailyInsight;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

public interface AiDailyInsightRepository extends JpaRepository<AiDailyInsight, UUID> {
    Optional<AiDailyInsight> findByTypeAndInsightDate(String type, LocalDate insightDate);
}
