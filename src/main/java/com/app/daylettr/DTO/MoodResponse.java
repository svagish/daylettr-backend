package com.app.daylettr.DTO;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class MoodResponse {
    private String moodLabel;
    private String summary;
    /** 0 - 100 */
    private int positivityScore;
    private int notesAnalyzed;

    public MoodResponse() {
    }

    public MoodResponse(String moodLabel, String summary, int positivityScore, int notesAnalyzed) {
        this.moodLabel = moodLabel;
        this.summary = summary;
        this.positivityScore = positivityScore;
        this.notesAnalyzed = notesAnalyzed;
    }
}
