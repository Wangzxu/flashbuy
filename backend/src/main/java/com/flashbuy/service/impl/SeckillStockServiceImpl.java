package com.flashbuy.service.impl;

import com.flashbuy.common.RedisKeys;
import com.flashbuy.common.SeckillReserveStatus;
import com.flashbuy.common.SeckillStockMutationStatus;
import com.flashbuy.service.SeckillStockService;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.util.Arrays;
import java.util.List;

/**
 * 负责Redis预扣、提交确认和失败释放，不创建数据库订单。
 *
 * @author Wangzxu
 */
@Service
public class SeckillStockServiceImpl implements SeckillStockService {

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> reserveScript;
    private final DefaultRedisScript<Long> confirmScript;
    private final DefaultRedisScript<Long> releaseScript;
    private final DefaultRedisScript<Long> cancelScript;

    public SeckillStockServiceImpl(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.reserveScript = loadScript("seckill-reserve.lua");
        this.confirmScript = loadScript("seckill-confirm.lua");
        this.releaseScript = loadScript("seckill-release.lua");
        this.cancelScript = loadScript("seckill-cancel-stock.lua");
    }

    @Override
    public SeckillReserveStatus reserve(Long userId, Long goodsId, String requestId) {
        validateRequest(userId, requestId);

        Long result = redisTemplate.execute(reserveScript, keys(goodsId),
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

    @Override
    public SeckillStockMutationStatus confirm(Long userId, Long goodsId, String requestId, Long orderId) {
        validateRequest(userId, requestId);
        Assert.isTrue(orderId != null && orderId > 0, "订单ID必须大于0");
        return mutationResult(redisTemplate.execute(confirmScript, keysWithPublishIndex(goodsId),
                userId.toString(), requestId, orderId.toString()), "确认");
    }

    @Override
    public SeckillStockMutationStatus release(Long userId, Long goodsId, String requestId) {
        validateRequest(userId, requestId);
        return mutationResult(redisTemplate.execute(releaseScript, keysWithPublishIndex(goodsId),
                userId.toString(), requestId), "释放");
    }

    @Override
    public SeckillStockMutationStatus restoreCancelledOrderStock(Long userId, Long goodsId, Long orderId,
                                                               Integer goodsCount) {
        Assert.isTrue(userId != null && userId > 0, "用户ID必须大于0");
        Assert.isTrue(orderId != null && orderId > 0, "订单ID必须大于0");
        Assert.isTrue(goodsCount != null && goodsCount > 0, "恢复数量必须大于0");
        return mutationResult(redisTemplate.execute(cancelScript, keys(goodsId),
                userId.toString(), orderId.toString(), goodsCount.toString()), "取消库存恢复");
    }

    private SeckillStockMutationStatus mutationResult(Long result, String operation) {
        if (result == null) {
            throw new RedisSystemException(operation + "脚本未返回结果，需核对本次requestId", null);
        }
        try {
            return SeckillStockMutationStatus.fromCode(result);
        } catch (IllegalArgumentException exception) {
            throw new RedisSystemException(operation + "脚本返回未知结果，需核对本次requestId", exception);
        }
    }

    private void validateRequest(Long userId, String requestId) {
        Assert.isTrue(userId != null && userId > 0, "用户ID必须大于0");
        Assert.isTrue(requestId != null && requestId.matches("[0-9a-f]{32}"),
                "requestId必须是32位小写十六进制UUID");
    }

    private List<String> keys(Long goodsId) {
        return Arrays.asList(RedisKeys.seckillStock(goodsId), RedisKeys.seckillActivity(goodsId),
                RedisKeys.seckillReservations(goodsId));
    }

    private List<String> keysWithPublishIndex(Long goodsId) {
        return Arrays.asList(RedisKeys.seckillStock(goodsId), RedisKeys.seckillActivity(goodsId),
                RedisKeys.seckillReservations(goodsId), RedisKeys.seckillPublishDue(goodsId));
    }

    private DefaultRedisScript<Long> loadScript(String file) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/" + file));
        script.setResultType(Long.class);
        return script;
    }
}
