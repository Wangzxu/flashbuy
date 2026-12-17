-- 下单确认/释放的持久同步任务，可重复执行；先执行order.sql。
SET NAMES utf8mb4;
USE `flashbuy`;

CREATE TABLE IF NOT EXISTS `seckill_stock_sync_task` (
    `request_id` CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `user_id` BIGINT UNSIGNED NOT NULL,
    `goods_id` BIGINT UNSIGNED NOT NULL,
    `action` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'CONFIRM或RELEASE，创建后不改变',
    `order_id` BIGINT UNSIGNED DEFAULT NULL COMMENT '确认任务对应的订单；释放任务为空',
    `status` TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0待处理，1完成，2冲突待核对',
    `attempts` INT UNSIGNED NOT NULL DEFAULT 0,
    `next_attempt_at` DATETIME NOT NULL,
    `last_error` VARCHAR(255) DEFAULT NULL,
    PRIMARY KEY (`request_id`),
    UNIQUE KEY `uk_stock_sync_order` (`order_id`),
    KEY `idx_stock_sync_due` (`status`, `next_attempt_at`, `request_id`),
    CONSTRAINT `fk_stock_sync_order` FOREIGN KEY (`order_id`) REFERENCES `order_info` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='已知下单事务结果的Redis确认与释放任务';
