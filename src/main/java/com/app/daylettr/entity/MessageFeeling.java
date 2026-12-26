package com.app.daylettr.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.UUID;

/**
 * One stored feeling for a note, in strongest-first order ({@code position}
 * 0 = strongest). The closed vocabulary of feeling labels is enforced by the
 * analysis job, so the feelings-today endpoint is a plain DISTINCT query over
 * these rows.
 */
@AllArgsConstructor
@NoArgsConstructor
@Getter
@Setter
@Entity
@Table(name = "message_feeling")
public class MessageFeeling {
    @GeneratedValue
    @Column(name = "id")
    @Id
    private UUID id;

    @Column(name = "message_id")
    private UUID messageId;

    /** One of the fixed 20-word feeling vocabulary. */
    @Column(name = "feeling", length = 16)
    private String feeling;

    /** 0 = strongest, 1 = next, ... */
    @Column(name = "position")
    private int position;
}
