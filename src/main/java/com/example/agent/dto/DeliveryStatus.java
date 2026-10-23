package com.example.agent.dto;

import com.baomidou.mybatisplus.annotation.EnumValue;
import lombok.Getter;

@Getter
public enum DeliveryStatus {
    SENDING, ACCEPTED, FAILED, UNKNOWN, SIMULATED;

    @EnumValue
    private final String value;

    DeliveryStatus() {
        this.value = name();
    }
}
