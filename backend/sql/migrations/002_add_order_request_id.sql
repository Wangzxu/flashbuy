-- 为已有订单表增加Redis预扣请求ID。先执行order.sql创建订单表。
-- 可重复执行，不清空订单、不回填或覆盖历史请求ID。
SET NAMES utf8mb4;
USE `flashbuy`;

SET @flashbuy_request_id_column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'order_info'
      AND COLUMN_NAME = 'request_id'
);

SET @flashbuy_request_id_ddl = IF(
    @flashbuy_request_id_column_exists = 0,
    'ALTER TABLE `order_info` ADD COLUMN `request_id` CHAR(32) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT ''Redis预扣请求ID；历史订单可为空'' AFTER `id`',
    'SELECT ''request_id already exists; existing values preserved'' AS migration_status'
);
PREPARE flashbuy_request_id_stmt FROM @flashbuy_request_id_ddl;
EXECUTE flashbuy_request_id_stmt;
DEALLOCATE PREPARE flashbuy_request_id_stmt;

SET @flashbuy_request_id_index_exists = (
    SELECT COUNT(*)
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'order_info'
      AND INDEX_NAME = 'uk_order_info_request_id'
);

SET @flashbuy_request_id_ddl = IF(
    @flashbuy_request_id_index_exists = 0,
    'ALTER TABLE `order_info` ADD UNIQUE KEY `uk_order_info_request_id` (`request_id`)',
    'SELECT ''uk_order_info_request_id already exists'' AS migration_status'
);
PREPARE flashbuy_request_id_stmt FROM @flashbuy_request_id_ddl;
EXECUTE flashbuy_request_id_stmt;
DEALLOCATE PREPARE flashbuy_request_id_stmt;
