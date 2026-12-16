package com.flashbuy.service.impl;

import com.flashbuy.common.RedisKeys;
import com.flashbuy.common.SeckillReserveStatus;
import com.flashbuy.service.SeckillStockService;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.util.Arrays;

/**
 * 只负责Redis预扣，不创建数据库订单。
 *
 * @author Wangzxu
 */
@Service
public class SeckillStockServiceImpl implements SeckillStockService {

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> reserveScript;

    public SeckillStockServiceImpl(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.reserveScript = new DefaultRedisScript<>();
        this.reserveScript.setLocation(new ClassPathResource("lua/seckill-reserve.lua"));
        this.reserveScript.setResultType(Long.class);
    }

    @Override
    public SeckillReserveStatus reserve(Long userId, Long goodsId, String requestId) {
        Assert.isTrue(userId != null && userId > 0, "用户ID必须大于0");
        Assert.isTrue(requestId != null && requestId.matches("[0-9a-f]{32}"),
                "requestId必须是32位小写十六进制UUID");

        Long result = redisTemplate.execute(reserveScript, Arrays.asList(
                        RedisKeys.seckillStock(goodsId),
                        RedisKeys.seckillActivity(goodsId),
                        RedisKeys.seckillReservations(goodsId)),
                userId.toString(), requestId, Long.toString(System.currentTimeMillis()));

        if (result == null) {
            throw new RedisSystemException("预扣脚本未返回结果，需核对本次requestId", null);
        }
        try {
            return SeckillReserveStatus.fromCode(result);
        } catch (IllegalArgumentException exception) {
            throw new RedisSystemException("预扣脚本返回未知结果，需核对本次requestId", exception);
        }
    }
}
