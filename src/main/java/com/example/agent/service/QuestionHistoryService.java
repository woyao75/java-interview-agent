package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.PushProperties;
import com.example.agent.entity.PushRecord;
import com.example.agent.repository.PushRecordRepository;
import com.example.agent.util.RedisKeys;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

@Service
public class QuestionHistoryService {
    private final StringRedisTemplate redis;
    private final PushRecordRepository records;
    private final PushProperties properties;
    private final Clock clock;

    public QuestionHistoryService(StringRedisTemplate redis, PushRecordRepository records,
                                  PushProperties properties, Clock clock) {
        this.redis = redis;
        this.records = records;
        this.properties = properties;
        this.clock = clock;
    }

    public Set<Long> recentQuestionIds(String userOpenid) {
        String appId = properties.getQq().getAppId();
        String key = RedisKeys.questionHistory(appId, userOpenid);
        long cutoff = clock.millis() - properties.getDedupWindow().toMillis();
        try {
            ZSetOperations<String, String> zsets = redis.opsForZSet();
            Objects.requireNonNull(zsets.removeRangeByScore(key, Double.NEGATIVE_INFINITY, cutoff));
            Set<String> members = Objects.requireNonNull(zsets.range(key, 0, -1));
            Set<Long> excluded = new HashSet<>();
            for (String member : members) {
                excluded.add(Long.valueOf(member));
            }

            // 从 Redis 成功记录修复滚动窗口漏写；Redis 整体丢失无法靠此恢复。
            LocalDateTime cutoffTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(cutoff),
                    properties.zoneId());
            List<PushRecord> accepted = Objects.requireNonNull(
                    records.selectRecentAccepted(appId, userOpenid, cutoffTime));
            Map<Long, Long> latestScores = new HashMap<>();
            for (PushRecord record : accepted) {
                Long questionId = Objects.requireNonNull(record.getQuestionId());
                long score = Objects.requireNonNull(record.getUpdatedAt()).atZone(properties.zoneId())
                        .toInstant().toEpochMilli();
                if (score > cutoff) {
                    excluded.add(questionId);
                    latestScores.merge(questionId, score, Math::max);
                }
            }
            boolean repaired = false;
            for (Map.Entry<Long, Long> entry : latestScores.entrySet()) {
                String member = entry.getKey().toString();
                Double cachedScore = zsets.score(key, member);
                // 修复不能用较旧的归档记录覆盖较新的窗口时间。
                if (cachedScore == null || cachedScore < entry.getValue()) {
                    Objects.requireNonNull(zsets.add(key, member, entry.getValue()));
                    repaired = true;
                }
            }
            if (repaired) {
                requireExpiry(key);
            }
            return Set.copyOf(excluded);
        } catch (RuntimeException ex) {
            throw new DependencyUnavailableException("HISTORY_DEPENDENCY_FAILURE",
                    "去重历史读取或修复失败，必须停止本轮发送", ex);
        }
    }

    // 只允许编排层在 QQ 明确 ACCEPTED 后调用；失败、未知和模拟均不能调用。
    public void recordAccepted(String userOpenid, long questionId, Instant acceptedAt) {
        String key = RedisKeys.questionHistory(properties.getQq().getAppId(), userOpenid);
        try {
            Objects.requireNonNull(redis.opsForZSet().add(key, Long.toString(questionId),
                    acceptedAt.toEpochMilli()));
            requireExpiry(key);
        } catch (RuntimeException ex) {
            throw new DependencyUnavailableException("HISTORY_WRITE_FAILURE",
                    "QQ 已接受，但 Redis 成功历史写入失败；不得再次发送补偿", ex);
        }
    }

    private void requireExpiry(String key) {
        if (!Boolean.TRUE.equals(redis.expire(key, properties.getHistoryKeyTtl()))) {
            throw new IllegalStateException("成功历史 key 的空闲 TTL 设置失败");
        }
    }
}
