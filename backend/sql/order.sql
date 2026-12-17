-- 同步秒杀下单所需的订单表。先执行 init.sql 和 login.sql。
-- 可重复执行：只创建不存在的表，不清空或覆盖已有业务数据。
SET NAMES utf8mb4;
SET time_zone = '+08:00';
USE `flashbuy`;

CREATE TABLE IF NOT EXISTS `order_info` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '订单ID',
    `request_id` CHAR(32) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT 'Redis预扣请求ID；历史订单可为空',
    `user_id` BIGINT UNSIGNED NOT NULL COMMENT '下单用户ID',
    `goods_id` BIGINT UNSIGNED NOT NULL COMMENT '商品ID',
    `goods_name` VARCHAR(128) NOT NULL COMMENT '下单时的商品名称快照',
    `goods_count` INT UNSIGNED NOT NULL DEFAULT 1 COMMENT '购买数量；秒杀阶段固定为1',
    `goods_price` DECIMAL(10, 2) NOT NULL COMMENT '下单时的实际成交单价快照',
    `status` TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '订单状态：0待支付，1已支付，2已关闭',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间（北京时间）',
    `pay_time` DATETIME DEFAULT NULL COMMENT '支付时间（北京时间），未支付时为空',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_info_request_id` (`request_id`),
    KEY `idx_order_info_user_create_time` (`user_id`, `create_time`),
    KEY `idx_order_info_goods_id` (`goods_id`),
    CONSTRAINT `fk_order_info_user`
        FOREIGN KEY (`user_id`) REFERENCES `miaosha_user` (`id`),
    CONSTRAINT `fk_order_info_goods`
        FOREIGN KEY (`goods_id`) REFERENCES `goods` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='订单；保留下单时的商品名称和成交价格';

CREATE TABLE IF NOT EXISTS `miaosha_order` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '秒杀购买记录ID',
    `user_id` BIGINT UNSIGNED NOT NULL COMMENT '秒杀用户ID',
    `goods_id` BIGINT UNSIGNED NOT NULL COMMENT '秒杀商品ID',
    `order_id` BIGINT UNSIGNED NOT NULL COMMENT '对应order_info.id',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_goods` (`user_id`, `goods_id`),
    UNIQUE KEY `uk_order_id` (`order_id`),
    KEY `idx_miaosha_order_goods_id` (`goods_id`),
    CONSTRAINT `fk_miaosha_order_user`
        FOREIGN KEY (`user_id`) REFERENCES `miaosha_user` (`id`),
    CONSTRAINT `fk_miaosha_order_goods`
        FOREIGN KEY (`goods_id`) REFERENCES `miaosha_goods` (`goods_id`),
    CONSTRAINT `fk_miaosha_order_order`
        FOREIGN KEY (`order_id`) REFERENCES `order_info` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='秒杀购买记录；当前每件商品只对应一场活动';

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

-- 后续若支持同一商品参与多场活动，需要增加活动ID，并调整唯一约束。
-- 本脚本不插入订单样例，订单由下单接口在同一个事务中创建。
