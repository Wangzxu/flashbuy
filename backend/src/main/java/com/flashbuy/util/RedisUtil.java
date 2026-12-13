package com.flashbuy.util;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Redis 字符串操作工具。连接、超时等异常交给调用方处理。
 *
 * @author Wangzxu
 */
@Component
public class RedisUtil {

    private final StringRedisTemplate redisTemplate;

    public RedisUtil(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 一次操作同时设置值与过期时间；覆盖旧值及其过期时间。
     */
    public void set(String key, String value, Duration ttl) {
        checkKey(key);
        Assert.notNull(value, "Redis value must not be null");
        checkTtl(ttl);
        redisTemplate.opsForValue().set(key, value, ttl);
    }

    /**
     * key 不存在或已过期时返回 null。
     */
    public String get(String key) {
        checkKey(key);
        return redisTemplate.opsForValue().get(key);
    }

    /**
     * 原子地判断不存在并设置值和过期时间；已存在时保留原值与 TTL。
     */
    public boolean setIfAbsent(String key, String value, Duration ttl) {
        checkKey(key);
        Assert.notNull(value, "Redis value must not be null");
        checkTtl(ttl);
        return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(key, value, ttl));
    }

    public boolean delete(String key) {
        checkKey(key);
        return Boolean.TRUE.equals(redisTemplate.delete(key));
    }

    public boolean exists(String key) {
        checkKey(key);
        return Boolean.TRUE.equals(redisTemplate.hasKey(key));
    }

    /**
     * 为已存在的 key 更新有效期，不存在时返回 false。
     */
    public boolean expire(String key, Duration ttl) {
        checkKey(key);
        checkTtl(ttl);
        return Boolean.TRUE.equals(redisTemplate.expire(key, ttl));
    }

    /**
     * 剩余秒数：-2 表示 key 不存在，-1 表示未设置过期时间。
     */
    public Long getExpireSeconds(String key) {
        checkKey(key);
        return redisTemplate.getExpire(key, TimeUnit.SECONDS);
    }

    /**
     * 原子增减整数，delta 可为负数。已有 key 保留 TTL；新 key 不带过期时间。
     */
    public Long increment(String key, long delta) {
        checkKey(key);
        return redisTemplate.opsForValue().increment(key, delta);
    }

    private void checkKey(String key) {
        Assert.hasText(key, "Redis key must not be blank");
    }

    private void checkTtl(Duration ttl) {
        Assert.notNull(ttl, "Redis TTL must not be null");
        Assert.isTrue(!ttl.isNegative() && ttl.toMillis() > 0,
                "Redis TTL must be at least one millisecond");
    }
}
