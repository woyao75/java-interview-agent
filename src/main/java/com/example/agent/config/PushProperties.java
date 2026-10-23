package com.example.agent.config;

import java.time.Duration;
import java.time.ZoneId;
import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.scheduling.support.CronExpression;

@Getter
@Setter
@ConfigurationProperties(prefix = "push", ignoreUnknownFields = false)
public class PushProperties implements InitializingBean {
    private boolean enabled = false;
    private String cron = "0 0 9 * * ?";
    private String zone = "Asia/Shanghai";
    private Duration dedupWindow = Duration.ofDays(7);
    private Duration historyKeyTtl = Duration.ofDays(8);
    private Qq qq = new Qq();

    @Override
    public void afterPropertiesSet() {
        PropertyChecks.text(cron, "push.cron");
        PropertyChecks.require(CronExpression.isValidExpression(cron), "push.cron 不是合法的六段 Spring Cron");
        PropertyChecks.require("Asia/Shanghai".equals(zone), "push.zone 必须为 Asia/Shanghai");
        PropertyChecks.require(Duration.ofDays(7).equals(dedupWindow), "push.dedup-window 必须为 7d（168 小时）");
        PropertyChecks.positive(historyKeyTtl, "push.history-key-ttl");
        PropertyChecks.require(historyKeyTtl.compareTo(dedupWindow) > 0,
                "push.history-key-ttl 必须大于去重窗口，仅用于空闲清理");
        PropertyChecks.require(qq != null, "push.qq 不能为空");
        qq.validate();
    }

    public ZoneId zoneId() {
        return ZoneId.of(zone);
    }

    @Getter
    @Setter
    public static class Qq {
        private String mode = "mock";
        private String appId = "local-mock";
        private String clientSecret = "";
        private String botSecret = "";
        private String tokenUrl = "https://api.bot.qq.com/app/getAppAccessToken";
        private String apiBaseUrl = "https://api.bot.qq.com";
        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration readTimeout = Duration.ofSeconds(5);
        private Duration tokenSafetyMargin = Duration.ofSeconds(60);
        private Duration minMessageInterval = Duration.ofMillis(2100);
        private Duration webhookMaxClockSkew = Duration.ofSeconds(300);
        private Duration eventDedupTtl = Duration.ofHours(24);

        private void validate() {
            // 与后续 ConditionalOnProperty 的小写匹配保持一致，避免模式分支失效。
            PropertyChecks.require("mock".equals(mode) || "real".equals(mode),
                    "push.qq.mode 仅允许小写 mock 或 real");
            PropertyChecks.text(appId, "push.qq.app-id");
            PropertyChecks.require(appId.matches("[A-Za-z0-9_-]{1,64}"),
                    "push.qq.app-id 仅允许 1～64 位字母、数字、下划线或连字符");
            PropertyChecks.httpUrl(tokenUrl, "push.qq.token-url");
            PropertyChecks.httpUrl(apiBaseUrl, "push.qq.api-base-url");
            PropertyChecks.timeout(connectTimeout, "push.qq.connect-timeout");
            PropertyChecks.timeout(readTimeout, "push.qq.read-timeout");
            PropertyChecks.require(Duration.ofSeconds(60).equals(tokenSafetyMargin),
                    "push.qq.token-safety-margin 必须为 60s");
            PropertyChecks.positive(minMessageInterval, "push.qq.min-message-interval");
            PropertyChecks.require(minMessageInterval.compareTo(Duration.ofMillis(2100)) >= 0,
                    "push.qq.min-message-interval 不得小于 2100ms；只能增加间隔以收紧频率");
            PropertyChecks.positive(webhookMaxClockSkew, "push.qq.webhook-max-clock-skew");
            PropertyChecks.positive(eventDedupTtl, "push.qq.event-dedup-ttl");
            if ("real".equals(mode)) {
                PropertyChecks.require(!"local-mock".equals(appId), "real 模式不能使用占位 AppID local-mock");
                PropertyChecks.text(clientSecret, "real 模式的 push.qq.client-secret");
                PropertyChecks.text(botSecret, "real 模式的 push.qq.bot-secret");
            }
        }
    }
}
