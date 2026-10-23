-- 先在应用外创建 interview_agent 数据库，再启动应用。
-- 要求 MySQL 8.0.16+，以实际执行 CHECK 约束。
-- IF NOT EXISTS 不删除、不重建已有表；结构升级需另行迁移。
CREATE TABLE IF NOT EXISTS question (
    id BIGINT NOT NULL COMMENT '固定种子 ID，实体使用 IdType.INPUT',
    category VARCHAR(32) NOT NULL,
    difficulty TINYINT NOT NULL COMMENT '1基础，2进阶，3深入',
    content TEXT NOT NULL,
    answer TEXT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT chk_question_difficulty CHECK (difficulty IN (1, 2, 3))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS push_record (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '业务自增 ID，实体使用 IdType.AUTO',
    app_id VARCHAR(64) NOT NULL,
    user_openid VARCHAR(128) NOT NULL,
    question_id BIGINT NOT NULL,
    question_content TEXT NOT NULL COMMENT '本次题干快照，不保存答案',
    push_content TEXT NOT NULL,
    push_time DATETIME(3) NOT NULL COMMENT '发送尝试时间，使用 Asia/Shanghai',
    biz_date DATE NOT NULL COMMENT 'Asia/Shanghai 业务日期',
    delivery_status VARCHAR(16) NOT NULL,
    success TINYINT NOT NULL DEFAULT 0,
    error_msg TEXT NULL,
    qq_message_id VARCHAR(128) NULL,
    trace_id VARCHAR(128) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_push_daily_status (app_id, user_openid, biz_date, delivery_status),
    KEY idx_push_user_time (app_id, user_openid, push_time),
    CONSTRAINT chk_push_delivery_status CHECK (
        delivery_status IN ('SENDING', 'ACCEPTED', 'FAILED', 'UNKNOWN', 'SIMULATED')
    ),
    CONSTRAINT chk_push_success CHECK (
        (delivery_status = 'ACCEPTED' AND success = 1)
        OR (delivery_status IN ('SENDING', 'FAILED', 'UNKNOWN', 'SIMULATED') AND success = 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
