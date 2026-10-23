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
    private String promptLocation = "classpath:prompts/question_polish.txt";

    @Override
    public void afterPropertiesSet() {
        PropertyChecks.httpUrl(baseUrl, "llm.base-url");
        PropertyChecks.text(model, "llm.model");
        PropertyChecks.text(promptLocation, "llm.prompt-location");
        PropertyChecks.timeout(connectTimeout, "llm.connect-timeout");
        PropertyChecks.timeout(readTimeout, "llm.read-timeout");
        // API Key 缺失允许启动并回退；启用时模板必须由服务在初始化阶段验证。
    }
}
