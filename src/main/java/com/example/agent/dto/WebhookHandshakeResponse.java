package com.example.agent.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record WebhookHandshakeResponse(
        @JsonProperty("plain_token") String plainToken,
        String signature) {
}
