package com.flashbuy.common;

import org.springframework.util.Assert;

/**
 * Redis 业务 key 的统一入口。
 *
 * @author Wangzxu
 */
public final class RedisKeys {

    private static final String LOGIN_PREFIX = "flashbuy:login:";

    private RedisKeys() {
    }

    public static String loginToken(String token) {
        Assert.hasText(token, "Login token must not be blank");
        return LOGIN_PREFIX + token;
    }
}
