-- 取消订单与Redis库存同步的持久任务；与关闭订单、恢复MySQL库存同事务插入。
-- 可重复执行，不修改已有订单或任务。先执行order.sql。
SET NAMES utf8mb4;
USE `flashbuy`;

CREATE TABLE IF NOT EXISTS `order_cancel_stock_task` (
    `order_id` BIGINT UNSIGNED NOT NULL COMMENT '取消订单ID，同时作为任务幂等键',
    `user_id` BIGINT UNSIGNED NOT NULL,
    `goods_id` BIGINT UNSIGNED NOT NULL,
    `goods_count` INT UNSIGNED NOT NULL,
    `status` TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0待同步，1已完成，2数据冲突待核对',
    `attempts` INT UNSIGNED NOT NULL DEFAULT 0,
    `next_attempt_at` DATETIME NOT NULL,
    `last_error` VARCHAR(255) DEFAULT NULL,
    PRIMARY KEY (`order_id`),
    KEY `idx_cancel_stock_task_due` (`status`, `next_attempt_at`, `order_id`),
    CONSTRAINT `fk_cancel_stock_task_order` FOREIGN KEY (`order_id`) REFERENCES `order_info` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='取消订单后的Redis库存同步任务';
