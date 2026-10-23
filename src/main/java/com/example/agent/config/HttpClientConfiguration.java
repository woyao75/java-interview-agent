package com.example.agent.config;

import java.time.Clock;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.DefaultUriBuilderFactory;

@Configuration(proxyBeanMethods = false)
public class HttpClientConfiguration {
    @Bean("qqRestTemplate")
    public RestTemplate qqRestTemplate(RestTemplateBuilder builder, PushProperties properties) {
        PushProperties.Qq qq = properties.getQq();
        RestTemplate client = builder.setConnectTimeout(qq.getConnectTimeout())
                .setReadTimeout(qq.getReadTimeout()).build();
        client.setUriTemplateHandler(uriFactory());
        return client;
    }

    @Bean("llmRestTemplate")
    public RestTemplate llmRestTemplate(RestTemplateBuilder builder, LlmProperties properties) {
        RestTemplate client = builder.setConnectTimeout(properties.getConnectTimeout())
                .setReadTimeout(properties.getReadTimeout()).build();
        client.setUriTemplateHandler(uriFactory());
        return client;
    }

    @Bean
    public Clock clock() {
        // 时钟提供真实时间点，业务日期由 PushProperties.zoneId() 转换；测试可替换为固定时钟。
        return Clock.systemUTC();
    }

    private DefaultUriBuilderFactory uriFactory() {
        DefaultUriBuilderFactory factory = new DefaultUriBuilderFactory();
        // URI 模板变量严格编码，避免 openid 中的字符改变路径结构。
        factory.setEncodingMode(DefaultUriBuilderFactory.EncodingMode.TEMPLATE_AND_VALUES);
        return factory;
    }
}
