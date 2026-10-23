package com.example.agent.dto;

import java.util.List;

public record KnownUsersResponse(String appId, List<String> users) {
    public KnownUsersResponse {
        users = List.copyOf(users);
    }
}
