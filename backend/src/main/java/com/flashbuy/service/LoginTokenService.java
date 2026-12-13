package com.flashbuy.service;

import com.flashbuy.common.LoginConstants;
import com.flashbuy.common.RedisKeys;
import com.flashbuy.util.RedisUtil;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.util.UUID;

/** 共享登录态。解析 token 只访问 Redis，供后续秒杀鉴权复用。 @author Wangzxu */
@Service
public class LoginTokenService {
    private final RedisUtil redisUtil;

    public LoginTokenService(RedisUtil redisUtil) {
        this.redisUtil = redisUtil;
    }

    public String issueToken(Long userId) {
        Assert.isTrue(userId != null && userId > 0, "User ID must be positive");
        for (int attempt = 0; attempt < 3; attempt++) {
            String token = UUID.randomUUID().toString().replace("-", "");
            if (redisUtil.setIfAbsent(RedisKeys.loginToken(token),
                    userId.toString(), LoginConstants.TTL)) {
                return token;
            }
        }
        throw new IllegalStateException("Could not allocate a unique login token");
    }

    public Long getUserId(String token) {
        if (!validToken(token)) {
            return null;
        }
        String value = redisUtil.get(RedisKeys.loginToken(token));
        if (value == null) {
            return null;
        }
        try {
            long userId = Long.parseLong(value);
            if (userId > 0) {
                return userId;
            }
        } catch (NumberFormatException ignored) {
            // 损坏的登录态不应被当成合法用户，也不暴露缓存内容。
        }
        revoke(token);
        return null;
    }

    public void revoke(String token) {
        if (validToken(token)) {
            redisUtil.delete(RedisKeys.loginToken(token));
        }
    }

    private boolean validToken(String token) {
        return token != null && token.matches("[a-f0-9]{32}");
    }
}
