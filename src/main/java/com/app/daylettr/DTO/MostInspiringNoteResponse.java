package com.app.daylettr.DTO;

import lombok.Getter;
import lombok.Setter;

import java.util.UUID;

@Getter
@Setter
public class MostInspiringNoteResponse {
    private UUID messageId;
    private String content;
    private String reason;
    private int ratingSum;
    private int ratingCount;

    public MostInspiringNoteResponse() {
    }

    public MostInspiringNoteResponse(UUID messageId, String content, String reason,
                                     int ratingSum, int ratingCount) {
        this.messageId = messageId;
        this.content = content;
        this.reason = reason;
        this.ratingSum = ratingSum;
        this.ratingCount = ratingCount;
    }
}
