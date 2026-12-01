package com.app.daylettr.DTO;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ReframeResponse {
    private String original;
    private String reframed;

    public ReframeResponse() {
    }

    public ReframeResponse(String original, String reframed) {
        this.original = original;
        this.reframed = reframed;
    }
}
