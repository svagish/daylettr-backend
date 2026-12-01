package com.app.daylettr.DTO;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class FeelingsTodayResponse {

    private int count;
    private List<String> feelings;
    private int notesAnalyzed;

    public FeelingsTodayResponse() {}

    public FeelingsTodayResponse(int count, List<String> feelings, int notesAnalyzed) {
        this.count = count;
        this.feelings = feelings;
        this.notesAnalyzed = notesAnalyzed;
    }
}
