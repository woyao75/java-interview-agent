package com.example.agent.service;

import com.example.agent.dto.SendResult;
import com.example.agent.util.QqDiagnostics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@ConditionalOnProperty(prefix = "push.qq", name = "mode", havingValue = "mock", matchIfMissing = true)
public class MockQqSender implements QqSender {
    @Override
    public SendResult sendText(String userOpenid, String content) {
        log.info("[SIMULATED] QQ 模拟发送 user={} content={}", QqDiagnostics.maskedUser(userOpenid), content);
        return SendResult.simulated();
    }
}
