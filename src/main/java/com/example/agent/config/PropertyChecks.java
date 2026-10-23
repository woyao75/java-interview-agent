package com.example.agent.config;

import java.net.URI;
import java.time.Duration;

final class PropertyChecks {
    private PropertyChecks() {
    }

    static void require(boolean valid, String message) {
        if (!valid) {
            throw new IllegalArgumentException(message);
        }
    }

    static void text(String value, String name) {
        require(value != null && !value.isBlank(), name + " 不能为空");
    }

    static void positive(Duration value, String name) {
        require(value != null && value.compareTo(Duration.ofMillis(1)) >= 0,
                name + " 必须至少为 1ms");
        require(value.getNano() % 1_000_000 == 0, name + " 必须为整数毫秒，不能静默截断精度");
        try {
            value.toNanos();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException(name + " 超出支持的纳秒计时范围");
        }
    }

    static void timeout(Duration value, String name) {
        positive(value, name);
        require(value.compareTo(Duration.ofMillis(1)) >= 0
                        && value.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) <= 0,
                name + " 必须在 1ms 到 2147483647ms 之间");
    }

    static void httpUrl(String value, String name) {
        text(value, name);
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException ex) {
            // 不把包含配置原值的 URI 异常写入日志或向外传播。
            throw new IllegalArgumentException(name + " 必须是合法的 HTTP(S) URL");
        }
        boolean schemeValid = "https".equalsIgnoreCase(uri.getScheme())
                || "http".equalsIgnoreCase(uri.getScheme());
        require(schemeValid && uri.getHost() != null && !uri.getHost().isBlank()
                        && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                        && uri.getRawFragment() == null
                        && (uri.getPort() == -1 || (uri.getPort() >= 1 && uri.getPort() <= 65535)),
                name + " 必须是无用户信息、查询参数和片段的 HTTP(S) URL");
    }
}
