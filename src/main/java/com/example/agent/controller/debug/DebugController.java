package com.example.agent.controller.debug;

import com.example.agent.common.AppException;
import com.example.agent.common.Result;
import com.example.agent.config.PushProperties;
import com.example.agent.dto.KnownUsersResponse;
import com.example.agent.dto.PushBatchResult;
import com.example.agent.dto.QuestionPreview;
import com.example.agent.service.KnownUserService;
import com.example.agent.service.PushService;
import com.example.agent.service.QuestionService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(prefix = "debug", name = "api-enabled", havingValue = "true")
public class DebugController {
    private final PushService pushes;
    private final QuestionService questions;
    private final KnownUserService users;
    private final PushProperties properties;

    public DebugController(PushService pushes, QuestionService questions, KnownUserService users,
                            PushProperties properties) {
        this.pushes = pushes;
        this.questions = questions;
        this.users = users;
        this.properties = properties;
    }

    @PostMapping("/api/push/once")
    public ResponseEntity<Result<PushBatchResult>> pushOnce() {
        // push.enabled 仅控制调度，不阻止显式手动触发。
        PushBatchResult batch = pushes.pushOnce();
        return switch (batch.status()) {
            case COMPLETED -> ResponseEntity.ok(Result.ok(batch));
            case SKIPPED_BUSY -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Result.error(batch.reasonCode(), batch.message(), batch));
            case DEPENDENCY_FAILURE -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Result.error(batch.reasonCode(), batch.message(), batch));
            case PARTIAL_FAILURE -> ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Result.error(batch.reasonCode(), batch.message(), batch));
        };
    }

    @GetMapping("/api/question/random")
    public Result<QuestionPreview> randomQuestion() {
        QuestionPreview preview = questions.previewRandom().orElseThrow(() ->
                new AppException(HttpStatus.NOT_FOUND, "NO_QUESTION", "题库没有可预览的题目"));
        return Result.ok(preview);
    }

    @GetMapping("/api/qq/users")
    public Result<KnownUsersResponse> knownUsers() {
        return Result.ok(new KnownUsersResponse(properties.getQq().getAppId(), users.listUsers()));
    }
}
