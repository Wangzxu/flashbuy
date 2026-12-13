package com.flashbuy.common;

import java.time.Duration;

/** @author Wangzxu */
public final class LoginConstants {
    public static final String COOKIE_NAME = "token";
    public static final Duration TTL = Duration.ofMinutes(30);

    private LoginConstants() {
    }
}
