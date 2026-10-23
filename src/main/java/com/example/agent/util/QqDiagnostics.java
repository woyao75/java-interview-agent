package com.example.agent.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class QqDiagnostics {
    private QqDiagnostics() {
    }

    public static String safe(String value, String... secrets) {
        if (value == null) {
            return null;
        }
        String result = value;
        for (String secret : secrets) {
            if (secret != null && !secret.isBlank()) {
                result = result.replace(secret, "[REDACTED]");
            }
        }
        result = result.replaceAll("(?i)(QQBot|Bearer)\\s+[^\\s,;\"}]+", "$1 [REDACTED]")
                .replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " ");
        int count = result.codePointCount(0, result.length());
        return count > 200 ? result.substring(0, result.offsetByCodePoints(0, 200)) + "…" : result;
    }

    public static String maskedUser(String userOpenid) {
        if (userOpenid == null) {
            return "user:null";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(userOpenid.getBytes(StandardCharsets.UTF_8));
            return "user:" + HexFormat.of().formatHex(digest, 0, 6);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Java 17 必须提供 SHA-256", ex);
        }
    }
}
