package com.example.agent.dto;

public enum PushOutcome {
    ACCEPTED,
    FAILED,
    UNKNOWN,
    SIMULATED,
    SKIPPED_ALREADY_ACCEPTED,
    SKIPPED_SENDING,
    SKIPPED_UNKNOWN,
    SKIPPED_NO_QUESTION,
    SKIPPED_DEPENDENCY_FAILURE;

    public boolean isSkipped() {
        return switch (this) {
            case ACCEPTED, FAILED, UNKNOWN, SIMULATED -> false;
            default -> true;
        };
    }
}
