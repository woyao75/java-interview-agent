package com.example.agent.service;

import com.example.agent.config.LlmProperties;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

@Slf4j
@Service
public class OpenAiCompatibleLlmService implements LlmService {
    private static final int MAX_CODE_POINTS = 80;
    private final RestTemplate client;
    private final ObjectMapper mapper;
    private final ObjectReader responseReader;
    private final LlmProperties properties;
    private final String prompt;

    public OpenAiCompatibleLlmService(@Qualifier("llmRestTemplate") RestTemplate client,
                                      ObjectMapper mapper, LlmProperties properties,
                                      ResourceLoader resourceLoader) {
        this.client = client;
        this.mapper = mapper;
        this.responseReader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.properties = properties;
        this.prompt = loadPrompt(resourceLoader);
    }

    private String loadPrompt(ResourceLoader resourceLoader) {
        if (!properties.isEnabled()) {
            return "";
        }
        // 使用流读取，兼容 classpath、JAR 内资源和外置 Resource；不调用 getFile()。
        try (InputStream input = resourceLoader.getResource(properties.getPromptLocation()).getInputStream()) {
            String template = StreamUtils.copyToString(input, StandardCharsets.UTF_8);
            if (template.isBlank()) {
                throw new IllegalStateException("LLM 已启用，但 llm.prompt-location 指向空模板");
            }
            return template;
        } catch (IOException ex) {
            throw new IllegalStateException("LLM 已启用，但无法读取润色模板，请检查 llm.prompt-location", ex);
        }
    }

    @Override
    public String polish(String category, String questionContent) {
        Objects.requireNonNull(questionContent, "题干不能为空");
        if (!properties.isEnabled()) {
            return fallback("LLM_DISABLED", questionContent);
        }
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            return fallback("LLM_KEY_MISSING", questionContent);
        }
        try {
            String userContent = mapper.writeValueAsString(Map.of(
                    "category", category == null ? "" : category, "question", questionContent));
            Map<String, Object> body = Map.of(
                    "model", properties.getModel(),
                    "messages", List.of(Map.of("role", "system", "content", prompt),
                            Map.of("role", "user", "content", userContent)),
                    "stream", false);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(properties.getApiKey());
            String url = properties.getBaseUrl().replaceAll("/+$", "") + "/chat/completions";
            ResponseEntity<String> response = client.exchange(url, HttpMethod.POST,
                    new HttpEntity<>(body, headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                return fallback("LLM_HTTP_ERROR", questionContent);
            }
            if (response.getBody() == null || response.getBody().isBlank()) {
                return fallback("LLM_EMPTY_RESPONSE", questionContent);
            }
            JsonNode root = responseReader.readTree(response.getBody());
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                return fallback("LLM_RESPONSE_INVALID", questionContent);
            }
            JsonNode content = choices.path(0).path("message").path("content");
            if (!content.isTextual()) {
                return fallback("LLM_RESPONSE_INVALID", questionContent);
            }
            String polished = content.textValue().strip();
            if (polished.isBlank()) {
                return fallback("LLM_EMPTY_CONTENT", questionContent);
            }
            if (polished.codePointCount(0, polished.length()) > MAX_CODE_POINTS) {
                return fallback("LLM_CONTENT_TOO_LONG", questionContent);
            }
            if (polished.contains("```")) {
                return fallback("LLM_FORMAT_INVALID", questionContent);
            }
            return polished;
        } catch (ResourceAccessException ex) {
            String reason = ex.getMostSpecificCause() instanceof SocketTimeoutException
                    ? "LLM_TIMEOUT" : "LLM_NETWORK_ERROR";
            return fallback(reason, questionContent);
        } catch (RestClientResponseException ex) {
            return fallback("LLM_HTTP_ERROR", questionContent);
        } catch (JsonProcessingException ex) {
            return fallback("LLM_JSON_INVALID", questionContent);
        } catch (RestClientException ex) {
            return fallback("LLM_CLIENT_ERROR", questionContent);
        } catch (RuntimeException ex) {
            return fallback("LLM_UNEXPECTED_ERROR", questionContent);
        }
    }

    private String fallback(String reason, String original) {
        // 不记录响应全文、题干、API Key、请求头或底层异常消息。
        log.warn("LLM 润色降级 reason={}", reason);
        return original;
    }
}
