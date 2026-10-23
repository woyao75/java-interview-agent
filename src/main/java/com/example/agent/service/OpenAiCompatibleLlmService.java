package com.example.agent.service;

import com.example.agent.common.AppException;
import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.LlmProperties;
import com.example.agent.dto.GeneratedQuestion;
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
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.*;

@Slf4j
@Service
public class OpenAiCompatibleLlmService implements LlmService {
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
        // 流读取兼容 JAR 内资源，启用时缺少模板属于部署错误。
        try (InputStream input = resourceLoader.getResource(properties.getPromptLocation()).getInputStream()) {
            String template = StreamUtils.copyToString(input, StandardCharsets.UTF_8);
            if (template.isBlank()) {
                throw new IllegalStateException("LLM 已启用，但 llm.prompt-location 指向空生成模板");
            }
            return template;
        } catch (IOException ex) {
            throw new IllegalStateException("LLM 已启用，但无法读取生成模板，请检查 llm.prompt-location", ex);
        }
    }

    @Override
    public GeneratedQuestion generate(List<String> recentQuestions) {
        if (!properties.isEnabled()) {
            throw unavailable("LLM_DISABLED");
        }
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            throw unavailable("LLM_KEY_MISSING");
        }
        try {
            // 只传历史题干用于避重，不传 openid、参考答案、私聊或凭证。
            String userContent = mapper.writeValueAsString(Map.of("recent_questions", List.copyOf(recentQuestions)));
            Map<String, Object> body = Map.of("model", properties.getModel(),
                    "messages", List.of(Map.of("role", "system", "content", prompt),
                            Map.of("role", "user", "content", userContent)), "stream", false);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(properties.getApiKey());
            String url = properties.getBaseUrl().replaceAll("/+$", "") + "/chat/completions";
            ResponseEntity<String> response = client.exchange(url, HttpMethod.POST,
                    new HttpEntity<>(body, headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw unavailable("LLM_HTTP_ERROR");
            }
            if (response.getBody() == null || response.getBody().isBlank()) {
                throw invalid("LLM_EMPTY_RESPONSE");
            }
            JsonNode root = responseReader.readTree(response.getBody());
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                throw invalid("LLM_RESPONSE_INVALID");
            }
            JsonNode content = choices.path(0).path("message").path("content");
            if (!content.isTextual() || content.textValue().isBlank()) {
                throw invalid("LLM_EMPTY_CONTENT");
            }
            // 外层协议和模型返回的内层 JSON 都严格解析，拒绝重复字段、尾随正文和围栏。
            JsonNode generated = responseReader.readTree(content.textValue());
            if (generated == null || !generated.isObject() || generated.size() != 4
                    || !generated.path("category").isTextual() || !generated.path("content").isTextual()
                    || !generated.path("answer").isTextual() || !generated.path("difficulty").isIntegralNumber()
                    || !generated.path("difficulty").canConvertToInt()) {
                throw invalid("LLM_QUESTION_INVALID");
            }
            return new GeneratedQuestion(generated.path("category").textValue(),
                    generated.path("difficulty").intValue(), generated.path("content").textValue(),
                    generated.path("answer").textValue());
        } catch (ResourceAccessException ex) {
            throw unavailable(ex.getMostSpecificCause() instanceof SocketTimeoutException
                    ? "LLM_TIMEOUT" : "LLM_NETWORK_ERROR");
        } catch (RestClientResponseException ex) {
            throw unavailable("LLM_HTTP_ERROR");
        } catch (JsonProcessingException ex) {
            throw invalid("LLM_JSON_INVALID");
        } catch (RestClientException ex) {
            throw unavailable("LLM_CLIENT_ERROR");
        } catch (IllegalArgumentException ex) {
            throw invalid("LLM_QUESTION_INVALID");
        }
    }

    private DependencyUnavailableException unavailable(String reason) {
        // 不记录模型响应、请求头或底层异常信息，不用本地旧题补偿。
        log.warn("模型出题失败 reason={}", reason);
        return new DependencyUnavailableException(reason, "模型出题服务不可用，未执行 QQ 发送", null);
    }

    private AppException invalid(String reason) {
        log.warn("模型出题失败 reason={}", reason);
        return new AppException(HttpStatus.BAD_GATEWAY, reason, "模型返回的题目无效，未执行 QQ 发送");
    }
}
