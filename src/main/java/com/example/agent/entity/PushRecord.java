package com.example.agent.entity;

import com.example.agent.dto.DeliveryStatus;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class PushRecord {
    private Long id;
    private String appId;
    private String userOpenid;
    private Long questionId;
    private String questionContent;
    private String pushContent;
    private LocalDateTime pushTime;
    private LocalDate bizDate;
    private DeliveryStatus deliveryStatus;
    private Integer success;
    private String errorMsg;
    private String qqMessageId;
    private String traceId;
    private LocalDateTime createdAt;
    // ACCEPTED 完成更新时显式写入确认时间，用于恢复滚动成功窗口。
    private LocalDateTime updatedAt;
}
