-- 瞬购 FlashBuy 学习数据库：商品查询阶段。
-- 可重复执行：同主键或同商品的记录已存在时保留原数据，不清表、不覆盖。
-- 再次执行不会刷新已有记录的活动时间。

SET NAMES utf8mb4;
SET time_zone = '+08:00';

CREATE DATABASE IF NOT EXISTS `flashbuy`
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE `flashbuy`;

CREATE TABLE IF NOT EXISTS `goods` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '商品ID',
    `goods_name` VARCHAR(128) NOT NULL COMMENT '商品名称',
    `goods_title` VARCHAR(255) NOT NULL COMMENT '商品标题',
    `goods_img` VARCHAR(255) NOT NULL COMMENT '商品图片相对路径',
    `goods_detail` TEXT COMMENT '商品详情',
    `goods_price` DECIMAL(10, 2) NOT NULL DEFAULT 0.00 COMMENT '商品原价',
    `goods_stock` INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '普通商品库存',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='商品基础信息';

CREATE TABLE IF NOT EXISTS `miaosha_goods` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '秒杀记录ID',
    `goods_id` BIGINT UNSIGNED NOT NULL COMMENT '关联goods.id',
    `miaosha_price` DECIMAL(10, 2) NOT NULL DEFAULT 0.00 COMMENT '秒杀价格',
    `stock_count` INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '秒杀库存',
    `start_date` DATETIME NOT NULL COMMENT '开始时间（北京时间）',
    `end_date` DATETIME NOT NULL COMMENT '结束时间（北京时间）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_miaosha_goods_goods_id` (`goods_id`),
    CONSTRAINT `fk_miaosha_goods_goods`
        FOREIGN KEY (`goods_id`) REFERENCES `goods` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='秒杀商品；学习阶段每件商品对应一条秒杀记录';

-- 所有活动时间以本次初始化的北京时间为基准。
SET @seed_time = CURRENT_TIMESTAMP;

START TRANSACTION;

INSERT INTO `goods`
    (`id`, `goods_name`, `goods_title`, `goods_img`, `goods_detail`, `goods_price`, `goods_stock`)
VALUES
    (1, 'iPhone X', 'iPhone X 64GB 银色', '/img/iphonex.png',
     '进行中活动的测试商品，用于查询正常商品详情。', 3299.00, 100),
    (2, '华为 Mate 10', '华为 Mate 10 64GB', '/img/meta10.png',
     '进行中活动的测试商品，用于验证列表返回多条记录。', 2799.00, 200),
    (3, '小米 6', '小米 6 64GB 黑色', '/img/mi6.png',
     '尚未开始的测试商品，用于后续验证倒计时。', 1999.00, 300),
    (4, 'iPhone 8', 'iPhone 8 64GB 金色', '/img/iphone8.png',
     '活动已经结束的测试商品，用于后续验证结束状态。', 2499.00, 100),
    (5, 'iPhone X 售罄样例', 'iPhone X 64GB 秒杀售罄样例', '/img/iphonex.png',
     '活动进行中但秒杀库存为零，用于后续验证售罄处理。', 3299.00, 50)
ON DUPLICATE KEY UPDATE `id` = `id`;

INSERT INTO `miaosha_goods`
    (`id`, `goods_id`, `miaosha_price`, `stock_count`, `start_date`, `end_date`)
VALUES
    (1, 1, 1999.00, 10, DATE_SUB(@seed_time, INTERVAL 1 HOUR), DATE_ADD(@seed_time, INTERVAL 1 DAY)),
    (2, 2, 1699.00, 20, DATE_SUB(@seed_time, INTERVAL 1 HOUR), DATE_ADD(@seed_time, INTERVAL 1 DAY)),
    (3, 3, 999.00, 15, DATE_ADD(@seed_time, INTERVAL 1 DAY), DATE_ADD(@seed_time, INTERVAL 2 DAY)),
    (4, 4, 1299.00, 5, DATE_SUB(@seed_time, INTERVAL 2 DAY), DATE_SUB(@seed_time, INTERVAL 1 DAY)),
    (5, 5, 1999.00, 0, DATE_SUB(@seed_time, INTERVAL 1 HOUR), DATE_ADD(@seed_time, INTERVAL 1 DAY))
ON DUPLICATE KEY UPDATE `id` = `id`;

COMMIT;

-- 执行后核对数据。活动状态仅用于查询演示，库存是否售罄单独判断。
SELECT
    g.id,
    g.goods_name,
    g.goods_price,
    mg.miaosha_price,
    mg.stock_count,
    mg.start_date,
    mg.end_date,
    CASE
        WHEN CURRENT_TIMESTAMP < mg.start_date THEN '未开始'
        WHEN CURRENT_TIMESTAMP >= mg.end_date THEN '已结束'
        ELSE '进行中'
    END AS activity_status
FROM goods AS g
JOIN miaosha_goods AS mg ON mg.goods_id = g.id
ORDER BY g.id;
