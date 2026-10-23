package com.example.agent.service;

import com.example.agent.common.DependencyUnavailableException;
import com.example.agent.config.PushProperties;
import com.example.agent.util.RedisKeys;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class KnownUserService {
    private final StringRedisTemplate redis;
    private final PushProperties properties;

    public KnownUserService(StringRedisTemplate redis, PushProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public List<String> listUsers() {
        try {
            Set<String> users = Objects.requireNonNull(redis.opsForSet()
                    .members(RedisKeys.knownUsers(properties.getQq().getAppId())));
            for (String user : users) {
                if (user == null || user.isBlank() || user.length() > 128) {
                    throw new IllegalStateException("登记集合包含无效用户标识");
                }
            }
            return users.stream().sorted().toList();
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }
    }

    public void registerEvent(String userOpenid, String eventIdentity) {
        String appId = properties.getQq().getAppId();
        String processed = RedisKeys.processedEvent(appId, eventIdentity);
        try {
            Boolean exists = Objects.requireNonNull(redis.hasKey(processed));
            if (exists) {
                return;
            }
            // 先完成幂等 SADD，成功后再写处理标记。标记失败则返回 5xx 供平台重投。
            Objects.requireNonNull(redis.opsForSet().add(RedisKeys.knownUsers(appId), userOpenid));
            redis.opsForValue().set(processed, "1", properties.getQq().getEventDedupTtl());
        } catch (RuntimeException ex) {
            throw unavailable(ex);
        }
    }

    private DependencyUnavailableException unavailable(RuntimeException cause) {
        return new DependencyUnavailableException("KNOWN_USERS_UNAVAILABLE", "登记用户存储不可用", cause);
    }
}
