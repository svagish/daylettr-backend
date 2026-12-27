package com.app.daylettr.repository;

import com.app.daylettr.entity.MessageFeeling;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public interface MessageFeelingRepository extends JpaRepository<MessageFeeling, UUID> {

    /** All stored feelings for one note (position order), replaced on re-analysis. */
    List<MessageFeeling> findByMessageIdOrderByPositionAsc(UUID messageId);

    void deleteAllByMessageId(UUID messageId);

    /**
     * Distinct feeling labels stored for notes created since {@code start}.
     * The endpoint's live COUNT(DISTINCT feeling) — one indexed query, no LLM.
     */
    @Query("select distinct mf.feeling from MessageFeeling mf " +
            "where mf.messageId in (select m.id from Message m where m.createdAt >= :start)")
    List<String> findDistinctFeelingsSince(@Param("start") LocalDateTime start);

    /** Number of notes with at least one stored feeling since {@code start}. */
    @Query("select count(distinct mf.messageId) from MessageFeeling mf " +
            "where mf.messageId in (select m.id from Message m where m.createdAt >= :start)")
    long countDistinctMessagesWithFeelingsSince(@Param("start") LocalDateTime start);

    /**
     * Per-feeling counts for notes created since {@code start}, one row per
     * feeling: {@code [feeling, count]}. Drives the endpoint's frequency
     * ordering (most-occurring first) and its top-3 "gist".
     */
    @Query("select mf.feeling, count(mf) from MessageFeeling mf " +
            "where mf.messageId in (select m.id from Message m where m.createdAt >= :start) " +
            "group by mf.feeling")
    List<Object[]> findFeelingCountsSince(@Param("start") LocalDateTime start);
}
