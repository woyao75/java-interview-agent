package com.example.agent.util;

public final class RedisKeys {
    private RedisKeys() {
    }

    public static String questionHistory(String appId, String userOpenid) {
        return "pushed:question:" + appId + ":" + userOpenid;
    }

    public static String knownUsers(String appId) {
        return "qq:known_users:" + appId;
    }

    public static String accessToken(String appId) {
        return "qq:access_token:" + appId;
    }

    public static String processedEvent(String appId, String eventIdentity) {
        return "qq:processed_event:" + appId + ":" + eventIdentity;
    }
}
