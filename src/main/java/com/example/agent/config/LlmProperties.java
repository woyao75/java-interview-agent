package com.example.agent.config;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "llm", ignoreUnknownFields = false)
public class LlmProperties implements InitializingBean {
    private boolean enabled = false;
    private String baseUrl = "https://api.deepseek.com/v1";
    private String apiKey = "";
    private String model = "deepseek-chat";
    private Duration connectTimeout = Duration.ofSeconds(3);
    private Duration readTimeout = Duration.ofSeconds(10);
    private String promptLocation = "classpath:prompts/question_generate.txt";

    @Override
    public void afterPropertiesSet() {
        PropertyChecks.httpUrl(baseUrl, "llm.base-url");
        PropertyChecks.text(model, "llm.model");
        PropertyChecks.text(promptLocation, "llm.prompt-location");
        PropertyChecks.timeout(connectTimeout, "llm.connect-timeout");
        PropertyChecks.timeout(readTimeout, "llm.read-timeout");
        // 允许先启动检查装配；未启用或无 Key 时生成接口明确失败，不使用本地题库。
    }
}
