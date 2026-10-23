package com.example.agent.dto;

public record WebhookAck(int op) {
    public static WebhookAck success() {
        return new WebhookAck(12);
    }
}
