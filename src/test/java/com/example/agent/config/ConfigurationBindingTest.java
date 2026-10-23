package com.example.agent.config;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigurationBindingTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void packagedYamlBindsSafeDefaultsAndAllCustomKeysAreKnown() throws Exception {
        Map<String, Object> yaml = new java.util.HashMap<>();
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
                .forEach(source -> {
                    if (source instanceof org.springframework.core.env.EnumerablePropertySource<?> enumerable) {
                        for (String name : enumerable.getPropertyNames()) {
                            yaml.put(name, enumerable.getProperty(name));
                        }
                    }
                });
        runner.withInitializer(context -> context.getEnvironment().getPropertySources()
                .addLast(new org.springframework.core.env.MapPropertySource("application", yaml)))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    PushProperties push = context.getBean(PushProperties.class);
                    assertThat(push.isEnabled()).isFalse();
                    assertThat(push.getQq().getMode()).isEqualTo("mock");
                    assertThat(push.getQq().getAppId()).isEqualTo("local-mock");
                    assertThat(push.zoneId().getId()).isEqualTo("Asia/Shanghai");
                    assertThat(context.getBean(LlmProperties.class).isEnabled()).isFalse();
                    assertThat(context.getBean(DebugProperties.class).isApiEnabled()).isFalse();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "push.qq.mode=REAL", "push.qq.mode=other", "push.qq.mode=real",
            "push.dedup-window=6d", "push.history-key-ttl=7d", "push.zone=UTC",
            "push.qq.token-safety-margin=30s", "push.qq.min-message-interval=2000ms",
            "push.qq.min-message-interval=1000000d", "push.qq.webhook-max-clock-skew=0s",
            "push.qq.connect-timeout=1.5ms", "push.qq.read-timeout=-1s",
            "push.qq.token-url=https://secret:password@example.com/token",
            "llm.base-url=https://example.com/v1?api_key=secret",
            "llm.read-timeout=2147483648ms", "push.cron=not-a-cron", "push.qq.typo=true"
    })
    void invalidConfigurationFailsBeforeServingRequests(String setting) {
        runner.withPropertyValues(setting).run(context -> assertThat(context).hasFailed());
    }

    @Test
    void realCredentialsMustBeConfiguredInTheirOwnFields() {
        runner.withPropertyValues("push.qq.mode=real", "push.qq.app-id=123456",
                "push.qq.client-secret=client-secret", "push.qq.bot-secret=bot-secret")
                .run(context -> assertThat(context).hasNotFailed());
        runner.withPropertyValues("push.qq.mode=real", "push.qq.app-id=123456",
                "push.qq.client-secret=client-secret")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({PushProperties.class, LlmProperties.class, DebugProperties.class})
    static class PropertiesConfiguration {
    }
}
