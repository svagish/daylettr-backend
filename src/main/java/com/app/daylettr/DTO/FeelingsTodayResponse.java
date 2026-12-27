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

    /**
     * One templated sentence over the most-occurring stored feelings plus the
     * day's sentiment tone — e.g. "The community is feeling joy, calm and
     * gratitude today." Built server-side from stored rows, no LLM call.
     */
    private String gist;

    public FeelingsTodayResponse() {}

    public FeelingsTodayResponse(int count, List<String> feelings, int notesAnalyzed, String gist) {
        this.count = count;
        this.feelings = feelings;
        this.notesAnalyzed = notesAnalyzed;
        this.gist = gist;
    }
}
