package com.example.agent.dto;

import lombok.Getter;

@Getter
public enum DeliveryStatus {
    SENDING, ACCEPTED, FAILED, UNKNOWN, SIMULATED;

    private final String value;

    DeliveryStatus() {
        this.value = name();
    }
}
