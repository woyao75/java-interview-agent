package com.example.agent.service;

import com.example.agent.common.AppException;
import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.common.QqTokenException;
import com.example.agent.config.PushProperties;
import com.example.agent.dto.BatchStatus;
import com.example.agent.dto.DeliveryStatus;
import com.example.agent.dto.PushBatchResult;
import com.example.agent.dto.PushOutcome;
import com.example.agent.dto.SendResult;
import com.example.agent.dto.SendStatus;
import com.example.agent.dto.UserPushResult;
import com.example.agent.entity.PushRecord;
import com.example.agent.entity.Question;
import com.example.agent.util.QqDiagnostics;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class PushService {
    private final KnownUserService users;
    private final QuestionService questions;
    private final QqSender sender;
    private final PushRecordService records;
    private final QuestionHistoryService history;
    private final PushProperties properties;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();

    public PushService(KnownUserService users, QuestionService questions, QqSender sender,
                        PushRecordService records, QuestionHistoryService history,
                        PushProperties properties, Clock clock) {
        this.users = users;
        this.questions = questions;
        this.sender = sender;
        this.records = records;
        this.history = history;
        this.properties = properties;
        this.clock = clock;
    }

    public PushBatchResult pushOnce() {
        LocalDate date = businessDate(clock.instant());
        if (!running.compareAndSet(false, true)) {
            return PushBatchResult.of(BatchStatus.SKIPPED_BUSY, "SKIPPED_BUSY", "已有推送批次运行中",
                    date, List.of());
        }
        List<UserPushResult> results = new ArrayList<>();
        try {
            List<String> knownUsers = users.listUsers();
            if (knownUsers.isEmpty()) {
                log.info("暂无登记用户，请先给机器人发消息");
                return PushBatchResult.of(BatchStatus.COMPLETED, "NO_USERS",
                        "暂无登记用户，请先给机器人发消息", date, results);
            }
            boolean stopped = false;
            for (String user : knownUsers) {
                if (stopped) {
                    results.add(userResult(user, null, null, PushOutcome.SKIPPED_DEPENDENCY_FAILURE,
                            "BATCH_STOPPED", "运行依赖故障，本轮不再发送", null, false));
                    continue;
                }
                Attempt attempt;
                try {
                    attempt = pushUser(user);
                } catch (DependencyUnavailableException ex) {
                    log.error("推送依赖故障 code={} user={}", ex.getCode(), QqDiagnostics.maskedUser(user));
                    attempt = new Attempt(userResult(user, null, null, PushOutcome.SKIPPED_DEPENDENCY_FAILURE,
                            ex.getCode(), ex.getMessage(), null, false), true);
                } catch (AppException ex) {
                    attempt = new Attempt(userResult(user, null, null, PushOutcome.FAILED,
                            ex.getCode(), ex.getMessage(), null, false), false);
                } catch (RuntimeException ex) {
                    log.error("用户推送准备失败 type={} user={}", ex.getClass().getSimpleName(),
                            QqDiagnostics.maskedUser(user));
                    attempt = new Attempt(userResult(user, null, null, PushOutcome.FAILED,
                            "USER_PREPARATION_FAILED", "用户推送准备失败，未执行发送", null, false), false);
                }
                results.add(attempt.result());
                stopped = attempt.stop();
            }
            boolean partial = results.stream().anyMatch(UserPushResult::partialFailure);
            BatchStatus status = partial ? BatchStatus.PARTIAL_FAILURE
                    : stopped ? BatchStatus.DEPENDENCY_FAILURE : BatchStatus.COMPLETED;
            return PushBatchResult.of(status, status.name(),
                    stopped ? "本轮已因依赖故障停止，请核对逐用户结果" : "本轮处理完成", date, results);
        } catch (DependencyUnavailableException ex) {
            log.error("批次依赖故障 code={}", ex.getCode());
            return PushBatchResult.of(BatchStatus.DEPENDENCY_FAILURE, ex.getCode(), ex.getMessage(), date, results);
        } catch (RuntimeException ex) {
            log.error("批次异常 type={}", ex.getClass().getSimpleName());
            return PushBatchResult.of(BatchStatus.PARTIAL_FAILURE, "BATCH_ERROR", "批次异常终止", date, results);
        } finally {
            running.set(false);
        }
    }

    private Attempt pushUser(String user) {
        LocalDate checkedDate = businessDate(clock.instant());
        PushRecord blocker = records.dailyBlocker(user, checkedDate);
        if (blocker != null) {
            return blocked(user, blocker);
        }
        Optional<Question> selected = questions.generateForUser(user);
        if (selected.isEmpty()) {
            return new Attempt(userResult(user, null, null, PushOutcome.SKIPPED_NO_QUESTION,
                    "LLM_DUPLICATE_QUESTION", "模型生成了近 168 小时已成功发送的题目，本轮跳过", null, false), false);
        }
        Question question = selected.get();
        String content = question.getContent();
        Instant attemptedAt = clock.instant();
        LocalDate attemptDate = businessDate(attemptedAt);
        // LLM 请求可能跨越北京时间零点，写入发送记录前重新检查实际尝试日期。
        if (!attemptDate.equals(checkedDate)) {
            blocker = records.dailyBlocker(user, attemptDate);
            if (blocker != null) {
                return blocked(user, blocker);
            }
        }
        PushRecord record = records.createSending(user, question, content, attemptedAt);
        SendResult sendResult;
        boolean stop = false;
        try {
            sendResult = sender.sendText(user, content);
            if (sendResult == null) {
                throw new IllegalStateException("发送器没有返回结果");
            }
        } catch (DependencyUnavailableException ex) {
            // Token 或其缓存获取失败发生在消息提交前；鉴权重试前的请求也已明确拒绝。
            sendResult = new SendResult(SendStatus.FAILED,
                    ex instanceof QqTokenException token ? token.getHttpStatus() : null,
                    ex instanceof QqTokenException token ? token.getPlatformCode() : null,
                    "发送依赖不可用，停止本轮", ex instanceof QqTokenException token ? token.getTraceId() : null, null);
            log.error("发送依赖故障 code={} recordId={} user={}", ex.getCode(), record.getId(),
                    QqDiagnostics.maskedUser(user));
            stop = true;
        } catch (RuntimeException ex) {
            // 已进入发送器，异常位置无法证明请求未提交，保守记录 UNKNOWN。
            sendResult = new SendResult(SendStatus.UNKNOWN, null, null,
                    "发送器异常，提交结果待人工核对", null, null);
            log.error("发送器异常 type={} recordId={} user={}", ex.getClass().getSimpleName(), record.getId(),
                    QqDiagnostics.maskedUser(user));
        }
        Instant confirmedAt = Instant.ofEpochMilli(clock.millis());
        boolean partial = false;
        String reason = sendResult.status().name();
        try {
            records.finish(record, sendResult, confirmedAt);
        } catch (DependencyUnavailableException ex) {
            partial = true;
            stop = true;
            reason = ex.getCode();
            storageFailure(ex, record, sendResult);
        }
        if (sendResult.status() == SendStatus.ACCEPTED) {
            try {
                // 即使结果记录更新失败也尽力写成功窗口，绝不重新调用 QQ 补偿。
                history.recordAccepted(user, question.getId(), confirmedAt);
            } catch (DependencyUnavailableException ex) {
                partial = true;
                stop = true;
                reason = "DELIVERY_UPDATE_FAILED".equals(reason)
                        ? "DELIVERY_AND_HISTORY_WRITE_FAILED" : ex.getCode();
                storageFailure(ex, record, sendResult);
            }
        }
        return new Attempt(userResult(user, question.getId(), record.getId(),
                PushOutcome.valueOf(sendResult.status().name()), reason,
                partial ? "发送已有结果，但存储未完全确认；请人工核对，不得重复发送" : sendResult.message(),
                sendResult, partial), stop);
    }

    private Attempt blocked(String user, PushRecord record) {
        DeliveryStatus status = record.getDeliveryStatus();
        PushOutcome outcome = switch (status) {
            case ACCEPTED -> PushOutcome.SKIPPED_ALREADY_ACCEPTED;
            case SENDING -> PushOutcome.SKIPPED_SENDING;
            case UNKNOWN -> PushOutcome.SKIPPED_UNKNOWN;
            default -> throw new IllegalStateException("存储返回了非阻断状态");
        };
        String message = status == DeliveryStatus.ACCEPTED ? "当天已确认成功，跳过"
                : "当天存在待核对的 " + status + " 记录，禁止自动或手动重发";
        return new Attempt(userResult(user, record.getQuestionId(), record.getId(), outcome,
                outcome.name(), message, null, false), false);
    }

    private void storageFailure(DependencyUnavailableException ex, PushRecord record, SendResult result) {
        log.error("发送后存储失败 code={} recordId={} status={} traceId={} user={}", ex.getCode(),
                record.getId(), result.status(), result.traceId(), QqDiagnostics.maskedUser(record.getUserOpenid()));
    }

    private LocalDate businessDate(Instant instant) {
        return instant.atZone(properties.zoneId()).toLocalDate();
    }

    private UserPushResult userResult(String user, Long question, Long record, PushOutcome status,
                                       String code, String message, SendResult result, boolean partial) {
        return new UserPushResult(user, question, record, status, code, message, result, partial);
    }

    private record Attempt(UserPushResult result, boolean stop) {
    }
}
