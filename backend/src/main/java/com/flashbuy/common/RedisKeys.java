package com.flashbuy.common;

import org.springframework.util.Assert;

/**
 * Redis 业务 key 的统一入口。
 *
 * @author Wangzxu
 */
public final class RedisKeys {

    private static final String LOGIN_PREFIX = "flashbuy:login:";
    private static final String SECKILL_PREFIX = "flashbuy:seckill:";

    private RedisKeys() {
    }

    public static String loginToken(String token) {
        Assert.hasText(token, "Login token must not be blank");
        return LOGIN_PREFIX + token;
    }

    private static String seckillPrefix(Long goodsId) {
        Assert.isTrue(
                goodsId != null && goodsId > 0,
                "商品ID必须大于0");

        return SECKILL_PREFIX + "{" + goodsId + "}:";
    }


    public static String seckillStock(Long goodsId) {
        return seckillPrefix(goodsId) + "stock";
    }

    public static String seckillActivity(Long goodsId) {
        return seckillPrefix(goodsId) + "activity";
    }

    public static String seckillReservations(Long goodsId) {
        return seckillPrefix(goodsId) + "reservations";
    }

    public static String seckillPublishDue(Long goodsId) {
        return seckillPrefix(goodsId) + "publish-due";
    }
}
