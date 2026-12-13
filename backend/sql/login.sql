-- 登录功能的用户表与测试账号；请先执行 init.sql 创建 flashbuy 数据库。
-- 可重复执行：保留已有相同ID或手机号的用户，不覆盖密码。
SET NAMES utf8mb4;
SET time_zone = '+08:00';
USE `flashbuy`;

CREATE TABLE IF NOT EXISTS `miaosha_user` (
    `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '用户ID',
    `mobile` VARCHAR(11) NOT NULL COMMENT '登录手机号',
    `password_hash` VARCHAR(255) NOT NULL COMMENT 'BCrypt密码哈希，不存储明文密码',
    `nickname` VARCHAR(64) NOT NULL COMMENT '用户昵称',
    `status` TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '账号状态：0禁用，1正常',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间（北京时间）',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_miaosha_user_mobile` (`mobile`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='秒杀用户；供登录和登录态校验使用';

START TRANSACTION;

-- 仅供本地学习的两个测试账号，测试密码均为 Test123456。
-- 两个哈希使用独立随机盐生成，登录时通过 BCrypt 的 matches 方法校验。
INSERT INTO `miaosha_user` (`id`, `mobile`, `password_hash`, `nickname`)
VALUES
    (1, '13800000001', '$2a$10$04WY3rv3DMGQbqBGHA.SK.l4DizWrIR97P4Exc7kb399E9Lgy7LJG', '测试用户一'),
    (2, '13800000002', '$2a$10$lQs.zL9reOfgB32opL4L..qeL0uzRHQFad.X2/TAlaMDm1C7eMjXi', '测试用户二')
ON DUPLICATE KEY UPDATE `id` = `id`;

COMMIT;

SELECT `id`, `mobile`, `nickname`, `status`, `create_time`
FROM `miaosha_user`
ORDER BY `id`;
