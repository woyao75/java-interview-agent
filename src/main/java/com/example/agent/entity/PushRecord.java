package com.example.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.example.agent.dto.DeliveryStatus;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@TableName("push_record")
public class PushRecord {
    @TableId(value = "id", type = IdType.AUTO)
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
    // ACCEPTED 完成更新时显式写入确认时间，用于恢复 Redis 成功窗口。
    private LocalDateTime updatedAt;
}
