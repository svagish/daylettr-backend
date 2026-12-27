package com.app.daylettr.repository;

import com.app.daylettr.entity.Message;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MessageRepository extends JpaRepository<Message, UUID> {
    // Finds the oldest message that hasn't been read yet
    Optional<Message> findFirstByIsReadFalseOrderByCreatedAtAsc();
    Optional<Message> findFirstByOrderByCreatedAtDesc();

    // For your "Yesterday's Notes" feature
    List<Message> findByCreatedAtBetweenOrderByCreatedAt(LocalDateTime start, LocalDateTime end);

    // Projection: only today's contents, used server-side to count community words
    @Query("select m.content from Message m where m.createdAt >= :start")
    List<String> findTodayContents(@Param("start") LocalDateTime start);

    // Notes not yet analyzed by the feelings job; oldest first, capped via the Pageable
    List<Message> findByFeelingsAnalyzedAtIsNullAndCreatedAtGreaterThanEqual(LocalDateTime since, org.springframework.data.domain.Pageable pageable);

    // Sentiment mix for notes analyzed since {@code start}: one [sentiment, count] row
    // per value. Feeds the feelings-today gist tone.
    @Query("select m.sentiment, count(m) from Message m " +
            "where m.createdAt >= :start and m.sentiment is not null " +
            "group by m.sentiment")
    List<Object[]> findSentimentCountsSince(@Param("start") LocalDateTime start);
}
