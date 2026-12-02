CREATE TABLE IF NOT EXISTS tb_shop_review (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    shop_id BIGINT UNSIGNED NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    score TINYINT UNSIGNED NOT NULL,
    content VARCHAR(255) NOT NULL,
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_shop_review_shop_time (shop_id, create_time, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS tb_seckill_stock_release (
    order_id BIGINT NOT NULL,
    voucher_id BIGINT UNSIGNED NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    retry_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (order_id),
    KEY idx_seckill_stock_release_retry (retry_time, order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS tb_normal_order_outbox (
    order_id BIGINT NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    voucher_id BIGINT UNSIGNED NOT NULL,
    retry_time TIMESTAMP NOT NULL,
    PRIMARY KEY (order_id),
    KEY idx_normal_order_outbox_retry (retry_time, order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS tb_payment_timeout (
    business VARCHAR(80) NOT NULL,
    order_id BIGINT NOT NULL,
    accepted_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    deliver_at BIGINT NOT NULL,
    retry_at DATETIME(3) NULL,
    PRIMARY KEY (business, order_id),
    KEY idx_payment_timeout_retry (retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 保留完成记录用于按来源、订单及超时轮次去重。retry_at 为 NULL 时无需后台处理。
CREATE TABLE IF NOT EXISTS tb_order_dead_letter (
    replay_id VARCHAR(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    source_queue VARCHAR(255) NOT NULL,
    body LONGBLOB NOT NULL,
    state VARCHAR(12) NOT NULL,
    retry_at DATETIME(3) NULL,
    PRIMARY KEY (replay_id),
    KEY idx_order_dead_letter_retry (retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- schema.sql 每次启动都会执行。旧数据保持 NULL，沿用原支付规则。
SET @timeout_ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='tb_voucher_order' AND column_name='pay_expire_at'), 'DO 0', 'ALTER TABLE tb_voucher_order ADD COLUMN pay_expire_at BIGINT NULL');
PREPARE timeout_stmt FROM @timeout_ddl;
EXECUTE timeout_stmt;
DEALLOCATE PREPARE timeout_stmt;

SET @timeout_ddl = IF(EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='tb_normal_order_outbox' AND column_name='accepted_at'), 'DO 0', 'ALTER TABLE tb_normal_order_outbox ADD COLUMN accepted_at BIGINT NULL, ADD COLUMN pay_expire_at BIGINT NULL');
PREPARE timeout_stmt FROM @timeout_ddl;
EXECUTE timeout_stmt;
DEALLOCATE PREPARE timeout_stmt;
