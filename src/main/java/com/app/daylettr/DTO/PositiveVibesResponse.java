package com.app.daylettr.DTO;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class PositiveVibesResponse {
    private String message;
    /** 1 (rough) - 5 (great) */
    private int vibeLevel;

    public PositiveVibesResponse() {
    }

    public PositiveVibesResponse(String message, int vibeLevel) {
        this.message = message;
        this.vibeLevel = vibeLevel;
    }
}
