package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.PushProperties;
import com.example.agent.dto.DeliveryStatus;
import com.example.agent.dto.SendResult;
import com.example.agent.dto.SendStatus;
import com.example.agent.entity.PushRecord;
import com.example.agent.entity.Question;
import com.example.agent.mapper.PushRecordMapper;
import com.example.agent.util.QqDiagnostics;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;

@Service
public class PushRecordService {
    private final PushRecordMapper mapper;
    private final PushProperties properties;

    public PushRecordService(PushRecordMapper mapper, PushProperties properties) {
        this.mapper = mapper;
        this.properties = properties;
    }

    public PushRecord dailyBlocker(String user, LocalDate date) {
        try {
            return mapper.selectDailyBlocker(properties.getQq().getAppId(), user, date);
        } catch (RuntimeException ex) {
            throw unavailable("DAILY_STATE_UNAVAILABLE", ex);
        }
    }

    public PushRecord createSending(String user, Question question, String content, Instant attemptedAt) {
        LocalDateTime time = local(attemptedAt);
        PushRecord record = new PushRecord();
        record.setAppId(properties.getQq().getAppId());
        record.setUserOpenid(user);
        record.setQuestionId(question.getId());
        record.setQuestionContent(question.getContent());
        record.setPushContent(content);
        record.setPushTime(time);
        record.setBizDate(time.toLocalDate());
        record.setDeliveryStatus(DeliveryStatus.SENDING);
        record.setSuccess(0);
        record.setCreatedAt(time);
        record.setUpdatedAt(time);
        try {
            if (mapper.insert(record) != 1 || record.getId() == null) {
                throw new IllegalStateException("SENDING 写入未确认");
            }
            return record;
        } catch (RuntimeException ex) {
            throw unavailable("SENDING_WRITE_FAILED", ex);
        }
    }

    public void finish(PushRecord record, SendResult result, Instant confirmedAt) {
        // 用新对象更新，避免更新失败时把内存中的 SENDING 误当成已持久化结果。
        PushRecord update = new PushRecord();
        update.setId(record.getId());
        update.setDeliveryStatus(DeliveryStatus.valueOf(result.status().name()));
        update.setSuccess(result.status() == SendStatus.ACCEPTED ? 1 : 0);
        update.setQqMessageId(result.messageId());
        update.setTraceId(result.traceId());
        update.setUpdatedAt(local(confirmedAt));
        if (result.status() != SendStatus.ACCEPTED) {
            update.setErrorMsg(QqDiagnostics.safe("status=" + result.status() + " http=" + result.httpStatus()
                    + " code=" + result.platformCode() + " message=" + result.message(),
                    properties.getQq().getClientSecret(), properties.getQq().getBotSecret()));
        }
        try {
            if (mapper.updateById(update) != 1) {
                throw new IllegalStateException("发送结果更新未确认");
            }
        } catch (RuntimeException ex) {
            throw unavailable("DELIVERY_UPDATE_FAILED", ex);
        }
    }

    private LocalDateTime local(Instant instant) {
        // 与 DATETIME(3) 和 Redis 毫秒 score 对齐。
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(instant.toEpochMilli()), properties.zoneId());
    }

    private DependencyUnavailableException unavailable(String code, RuntimeException cause) {
        return new DependencyUnavailableException(code, "推送记录存储失败，停止本轮发送", cause);
    }
}
