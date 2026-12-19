-- MQ 异步下单基础表。先执行 init.sql、login.sql 和 order.sql。
-- 可重复执行，只创建不存在的表，不清空或覆盖业务数据。
SET NAMES utf8mb4;
SET time_zone = '+08:00';
USE `flashbuy`;

CREATE TABLE IF NOT EXISTS `seckill_request` (
    `request_id` CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '一次购买尝试的请求ID',
    `user_id` BIGINT UNSIGNED NOT NULL,
    `goods_id` BIGINT UNSIGNED NOT NULL,
    `status` TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0处理中，1成功，2确定失败，3待核对',
    `reserved_at` DATETIME(3) NOT NULL COMMENT '可信的成功预扣时间，北京时间',
    `order_id` BIGINT UNSIGNED DEFAULT NULL,
    `failure_code` INT DEFAULT NULL COMMENT '确定业务失败时的ResultStatusOrder错误码',
    `last_error` VARCHAR(255) DEFAULT NULL COMMENT '内部排查信息，不直接返回前端',
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`request_id`),
    UNIQUE KEY `uk_seckill_request_order` (`order_id`),
    KEY `idx_seckill_request_status_updated` (`status`, `updated_at`, `request_id`),
    CONSTRAINT `fk_seckill_request_user` FOREIGN KEY (`user_id`) REFERENCES `miaosha_user` (`id`),
    CONSTRAINT `fk_seckill_request_goods` FOREIGN KEY (`goods_id`) REFERENCES `miaosha_goods` (`goods_id`),
    CONSTRAINT `fk_seckill_request_order` FOREIGN KEY (`order_id`) REFERENCES `order_info` (`id`),
    CONSTRAINT `ck_seckill_request_result` CHECK (
        (`status` = 0 AND `order_id` IS NULL AND `failure_code` IS NULL)
        OR (`status` = 1 AND `order_id` IS NOT NULL AND `failure_code` IS NULL)
        OR (`status` = 2 AND `order_id` IS NULL AND `failure_code` IS NOT NULL AND `failure_code` > 0)
        OR (`status` = 3 AND `order_id` IS NULL AND `failure_code` IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='异步秒杀请求与最终业务结果';

CREATE TABLE IF NOT EXISTS `seckill_message_outbox` (
    `message_id` CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '重发沿用同一消息ID',
    `request_id` CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `payload` TEXT NOT NULL COMMENT 'SeckillOrderMessage的固定JSON快照',
    `status` TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0待发送，1发送中，2发送已确认，3待核对',
    `attempts` INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '发送次数，同时作为回调版本号',
    `next_attempt_at` DATETIME(3) NOT NULL COMMENT '重试时间或发送租约到期时间',
    `last_error` VARCHAR(255) DEFAULT NULL,
    `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`message_id`),
    UNIQUE KEY `uk_seckill_outbox_request` (`request_id`),
    KEY `idx_seckill_outbox_due` (`status`, `next_attempt_at`, `message_id`),
    CONSTRAINT `fk_seckill_outbox_request` FOREIGN KEY (`request_id`) REFERENCES `seckill_request` (`request_id`),
    CONSTRAINT `ck_seckill_outbox_status` CHECK (`status` IN (0, 1, 2, 3))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='秒杀下单待发送消息；发送确认不代表订单成功';
