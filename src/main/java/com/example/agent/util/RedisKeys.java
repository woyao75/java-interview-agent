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

    public static String archiveSequence(String appId, String kind) {
        return "agent:sequence:" + appId + ":" + kind;
    }

    public static String questionArchive(String appId, long id) {
        return "agent:question:" + appId + ":" + id;
    }

    public static String pushRecord(String appId, long id) {
        return "agent:push_record:" + appId + ":" + id;
    }

    public static String dailyRecord(String appId, String user, java.time.LocalDate date) {
        return "agent:push_daily:" + appId + ":" + user + ":" + date;
    }

    public static String acceptedRecords(String appId, String user) {
        return "agent:accepted_records:" + appId + ":" + user;
    }
}
