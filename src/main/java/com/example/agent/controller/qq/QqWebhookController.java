package com.example.agent.controller.qq;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.PushProperties;
import com.example.agent.dto.WebhookAck;
import com.example.agent.dto.WebhookHandshakeResponse;
import com.example.agent.service.KnownUserService;
import com.example.agent.util.QqSignatureUtil;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@ConditionalOnProperty(prefix = "push.qq", name = "mode", havingValue = "real")
public class QqWebhookController {
    private final ObjectMapper mapper;
    private final QqSignatureUtil signatures;
    private final KnownUserService users;
    private final PushProperties.Qq qq;
    private final Clock clock;

    public QqWebhookController(ObjectMapper mapper, QqSignatureUtil signatures, KnownUserService users,
                                PushProperties properties, Clock clock) {
        this.mapper = mapper;
        this.signatures = signatures;
        this.users = users;
        this.qq = properties.getQq();
        this.clock = clock;
    }

    @PostMapping(value = "/api/qq/webhook", produces = "application/json")
    public ResponseEntity<?> receive(@RequestBody(required = false) byte[] rawBody,
            @RequestHeader(value = "X-Bot-Appid", required = false) String appId,
            @RequestHeader(value = "X-Signature-Ed25519", required = false) String signature,
            @RequestHeader(value = "X-Signature-Timestamp", required = false) String timestamp) {
        if (!qq.getAppId().equals(appId)) {
            return ResponseEntity.status(401).build();
        }
        try {
            int opcode = opcode(rawBody);
            if (opcode == 13) {
                JsonNode data = mapper.readTree(rawBody).path("d");
                String plain = text(data, "plain_token");
                String eventTs = text(data, "event_ts");
                if (plain == null || plain.isBlank() || !validSeconds(eventTs)) {
                    return ResponseEntity.badRequest().build();
                }
                // 握手不依赖普通事件签名 Header，也不套用普通事件的新鲜度规则。
                return ResponseEntity.ok(new WebhookHandshakeResponse(plain,
                        signatures.sign(qq.getBotSecret(), (eventTs + plain).getBytes(StandardCharsets.UTF_8))));
            }
            if (signature == null || signature.isBlank() || !validSeconds(timestamp)) {
                return ResponseEntity.status(401).build();
            }
            Instant signedAt = Instant.ofEpochSecond(Long.parseLong(timestamp));
            if (Duration.between(signedAt, clock.instant()).abs().compareTo(qq.getWebhookMaxClockSkew()) > 0) {
                return ResponseEntity.status(401).build();
            }
            byte[] prefix = timestamp.getBytes(StandardCharsets.UTF_8);
            byte[] message = new byte[prefix.length + rawBody.length];
            System.arraycopy(prefix, 0, message, 0, prefix.length);
            System.arraycopy(rawBody, 0, message, prefix.length, rawBody.length);
            if (!signatures.verify(qq.getBotSecret(), message, signature)) {
                return ResponseEntity.status(401).build();
            }
            JsonNode root = mapper.readTree(rawBody);
            if (opcode == 0) {
                String eventType = text(root, "t");
                JsonNode data = root.path("d");
                if (eventType == null || eventType.isBlank() || !data.isObject()) {
                    return ResponseEntity.badRequest().build();
                }
                if ("C2C_MESSAGE_CREATE".equals(eventType)) {
                    String user = text(data.path("author"), "user_openid");
                    String identity = text(root, "id");
                    if (identity == null || identity.isBlank()) {
                        String messageId = text(data, "id");
                        if (messageId == null || messageId.isBlank()) {
                            return ResponseEntity.badRequest().build();
                        }
                        identity = eventType + ":" + messageId;
                    }
                    if (user == null || user.isBlank() || user.length() > 128) {
                        return ResponseEntity.badRequest().build();
                    }
                    users.registerEvent(user, identity);
                }
            }
            // 只有已验签的未知事件可以成功 ACK；不执行 LLM 或推送流程。
            return ResponseEntity.ok(WebhookAck.success());
        } catch (IOException | IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        } catch (DependencyUnavailableException ex) {
            log.error("QQ 回调登记失败 code={}", ex.getCode());
            return ResponseEntity.status(503).build();
        } catch (RuntimeException ex) {
            log.error("QQ 回调处理异常 type={}", ex.getClass().getSimpleName());
            return ResponseEntity.internalServerError().build();
        }
    }

    private int opcode(byte[] rawBody) throws IOException {
        if (rawBody == null || rawBody.length == 0) {
            throw new IllegalArgumentException("回调正文为空");
        }
        // 仅扫描顶层 op 识别握手，其余内容跳过；验签仍使用收到的原始字节。
        try (JsonParser parser = mapper.getFactory().createParser(rawBody)) {
            parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IllegalArgumentException("回调必须是 JSON 对象");
            }
            Integer op = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME) {
                    throw new IllegalArgumentException("回调字段不合法");
                }
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                if ("op".equals(field)) {
                    if (value != JsonToken.VALUE_NUMBER_INT) {
                        throw new IllegalArgumentException("op 必须是整数");
                    }
                    op = parser.getIntValue();
                } else {
                    parser.skipChildren();
                }
            }
            if (op == null || parser.nextToken() != null) {
                throw new IllegalArgumentException("缺少 op 或包含多余 JSON");
            }
            return op;
        }
    }

    private boolean validSeconds(String value) {
        if (value == null || !value.matches("[0-9]{1,12}")) {
            return false;
        }
        try {
            Instant.ofEpochSecond(Long.parseLong(value));
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }
}
