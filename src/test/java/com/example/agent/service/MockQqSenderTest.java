package com.example.agent.service;

import com.example.agent.config.PushProperties;
import com.example.agent.dto.SendStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class MockQqSenderTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SenderConfiguration.class);

    @Test
    void mockModeNeedsNoCredentialsAndMakesNoHttpOrRedisCalls(CapturedOutput output) {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(QqSender.class);
            assertThat(context.getBean(QqSender.class)).isInstanceOf(MockQqSender.class);
            assertThat(context).doesNotHaveBean(QqTokenService.class);
            MockRestServiceServer http = MockRestServiceServer.bindTo(
                    context.getBean("qqRestTemplate", RestTemplate.class)).build();
            // Spring 会对 mock Bean 调用 Aware 和初始化回调，发送前清除这些生命周期调用。
            clearInvocations(context.getBean(StringRedisTemplate.class));

            assertEquals(SendStatus.SIMULATED, context.getBean(QqSender.class)
                    .sendText("mock-user", "模拟问题？").status());
            verifyNoInteractions(context.getBean(StringRedisTemplate.class));
            http.verify();
        });
        assertTrue(output.getAll().contains("[SIMULATED]"));
        assertTrue(output.getAll().contains("模拟问题？"));
    }

    @Test
    void realModeRegistersExactlyOneRealSenderWithoutCallingHttpAtStartup() {
        runner.withPropertyValues("push.qq.mode=real", "push.qq.app-id=123456",
                "push.qq.client-secret=test-client", "push.qq.bot-secret=test-bot").run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(QqSender.class)
                            .hasSingleBean(QqTokenService.class);
                    assertThat(context.getBean(QqSender.class)).isInstanceOf(RealQqSender.class);
                    verify(context.getBean(StringRedisTemplate.class), never()).opsForValue();
                    verify(context.getBean(StringRedisTemplate.class), never()).opsForZSet();
                    verify(context.getBean(StringRedisTemplate.class), never()).opsForSet();
                });
    }

    @Test
    void realModeRejectsPlaceholderAppIdAndMissingCredentials() {
        runner.withPropertyValues("push.qq.mode=real").run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(PushProperties.class)
    @Import({MockQqSender.class, RealQqSender.class, QqTokenService.class, QqMessageThrottler.class})
    static class SenderConfiguration {
        @Bean("qqRestTemplate")
        RestTemplate qqRestTemplate() {
            return new RestTemplate();
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        StringRedisTemplate stringRedisTemplate() {
            return mock(StringRedisTemplate.class);
        }
    }
}
