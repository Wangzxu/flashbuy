-- 仅供隔离的 H2 测试库使用，不连接本地 MySQL。
DROP TABLE IF EXISTS seckill_message_outbox;
DROP TABLE IF EXISTS seckill_request;
DROP TABLE IF EXISTS seckill_stock_sync_task;
DROP TABLE IF EXISTS order_cancel_stock_task;
DROP TABLE IF EXISTS miaosha_order;
DROP TABLE IF EXISTS order_info;
DROP TABLE IF EXISTS miaosha_goods;
DROP TABLE IF EXISTS goods;
DROP TABLE IF EXISTS miaosha_user;

CREATE TABLE miaosha_user (id BIGINT PRIMARY KEY);
CREATE TABLE goods (
    id BIGINT PRIMARY KEY,
    goods_name VARCHAR(128) NOT NULL,
    goods_title VARCHAR(255),
    goods_img VARCHAR(255),
    goods_detail TEXT,
    goods_price DECIMAL(10, 2) NOT NULL,
    goods_stock INT NOT NULL
);
CREATE TABLE miaosha_goods (
    id BIGINT PRIMARY KEY,
    goods_id BIGINT NOT NULL UNIQUE REFERENCES goods(id),
    miaosha_price DECIMAL(10, 2) NOT NULL,
    stock_count INT NOT NULL,
    start_date TIMESTAMP NOT NULL,
    end_date TIMESTAMP NOT NULL
);
CREATE TABLE order_info (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id CHAR(32),
    user_id BIGINT NOT NULL REFERENCES miaosha_user(id),
    goods_id BIGINT NOT NULL REFERENCES goods(id),
    goods_name VARCHAR(128) NOT NULL,
    goods_count INT NOT NULL DEFAULT 1,
    goods_price DECIMAL(10, 2) NOT NULL,
    status INT NOT NULL DEFAULT 0,
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    pay_time TIMESTAMP,
    CONSTRAINT uk_order_info_request_id UNIQUE (request_id)
);
CREATE TABLE miaosha_order (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES miaosha_user(id),
    goods_id BIGINT NOT NULL REFERENCES miaosha_goods(goods_id),
    order_id BIGINT NOT NULL REFERENCES order_info(id),
    CONSTRAINT uk_user_goods UNIQUE (user_id, goods_id),
    CONSTRAINT uk_order_id UNIQUE (order_id)
);

CREATE TABLE order_cancel_stock_task (
    order_id BIGINT PRIMARY KEY REFERENCES order_info(id),
    user_id BIGINT NOT NULL,
    goods_id BIGINT NOT NULL,
    goods_count INT NOT NULL,
    status INT NOT NULL DEFAULT 0,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NOT NULL,
    last_error VARCHAR(255)
);

CREATE TABLE seckill_stock_sync_task (
    request_id CHAR(32) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    goods_id BIGINT NOT NULL,
    action VARCHAR(16) NOT NULL,
    order_id BIGINT UNIQUE REFERENCES order_info(id),
    status INT NOT NULL DEFAULT 0,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NOT NULL,
    last_error VARCHAR(255)
);

CREATE TABLE seckill_request (
    request_id CHAR(32) PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES miaosha_user(id),
    goods_id BIGINT NOT NULL REFERENCES miaosha_goods(goods_id),
    status INT NOT NULL DEFAULT 0,
    reserved_at TIMESTAMP(3) NOT NULL,
    order_id BIGINT UNIQUE REFERENCES order_info(id),
    failure_code INT,
    last_error VARCHAR(255),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT ck_seckill_request_result CHECK (
        (status = 0 AND order_id IS NULL AND failure_code IS NULL)
        OR (status = 1 AND order_id IS NOT NULL AND failure_code IS NULL)
        OR (status = 2 AND order_id IS NULL AND failure_code IS NOT NULL AND failure_code > 0)
        OR (status = 3 AND order_id IS NULL AND failure_code IS NULL)
    )
);

CREATE TABLE seckill_message_outbox (
    message_id CHAR(32) PRIMARY KEY,
    request_id CHAR(32) NOT NULL UNIQUE REFERENCES seckill_request(request_id),
    payload TEXT NOT NULL,
    status INT NOT NULL DEFAULT 0 CHECK (status IN (0, 1, 2, 3)),
    attempts INT NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMP(3) NOT NULL,
    last_error VARCHAR(255),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

INSERT INTO miaosha_user (id) VALUES (1), (2);
INSERT INTO goods VALUES
    (3000000000, '测试商品', '商品标题', '/img/mi6.png', '商品详情', 29.99, 100);
INSERT INTO miaosha_goods VALUES
    (1, 3000000000, 19.90, 2, '2026-12-14 00:00:00', '2026-12-15 00:00:00');
