package com.example.agent.service;

import com.example.agent.dto.SendResult;

public interface QqSender {
    SendResult sendText(String userOpenid, String content);
}
