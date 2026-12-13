-- 已有 flashbuy 库的升级脚本；首次使用请先执行 login.sql。
-- 幂等增加账号状态，保留手机号、密码哈希、昵称、创建时间和已有状态。
SET NAMES utf8mb4;
USE `flashbuy`;

SET @flashbuy_status_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'flashbuy'
      AND TABLE_NAME = 'miaosha_user'
      AND COLUMN_NAME = 'status'
);

SET @flashbuy_status_ddl = IF(
    @flashbuy_status_exists = 0,
    'ALTER TABLE `miaosha_user` ADD COLUMN `status` TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT ''账号状态：0禁用，1正常'' AFTER `nickname`',
    'SELECT ''status already exists; existing values preserved'' AS migration_status'
);

PREPARE flashbuy_status_stmt FROM @flashbuy_status_ddl;
EXECUTE flashbuy_status_stmt;
DEALLOCATE PREPARE flashbuy_status_stmt;

SELECT `id`, `mobile`, `nickname`, `status`, `create_time`
FROM `miaosha_user`
ORDER BY `id`;
