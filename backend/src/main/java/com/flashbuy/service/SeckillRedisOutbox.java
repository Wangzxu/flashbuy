package com.flashbuy.service;

import com.flashbuy.common.RedisKeys;
import com.flashbuy.common.SeckillReserveStatus;
import lombok.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 异步入口原子登记发送任务。MQ 调用和业务终态处理由上层负责。 */
@Service
public class SeckillRedisOutbox {
    private final StringRedisTemplate redis;
    private final RedisScript<Long> reserveScript =
            RedisScript.of(new ClassPathResource("lua/seckill-reserve.lua"), Long.class);
    private final RedisScript<List> taskScript =
            RedisScript.of(new ClassPathResource("lua/seckill-publish-task.lua"), List.class);

    public SeckillRedisOutbox(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** clientRequestId 来自 DTO。相同用户、商品和尝试 ID 始终映射到同一服务端 ID。 */
    public Reservation reserve(Long userId, Long goodsId, String clientRequestId) {
        Assert.isTrue(userId != null && userId > 0, "用户ID必须大于0");
        Assert.isTrue(goodsId != null && goodsId > 0, "商品ID必须大于0");
        validateId(clientRequestId);
        String scope = "flashbuy:async-seckill:" + userId + ":" + goodsId + ":" + clientRequestId;
        String requestId = UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8))
                .toString().replace("-", "");
        Long result = redis.execute(reserveScript, Arrays.asList(RedisKeys.seckillStock(goodsId),
                        RedisKeys.seckillActivity(goodsId), RedisKeys.seckillReservations(goodsId),
                        RedisKeys.seckillPublishDue(goodsId)),
                userId.toString(), requestId, Long.toString(System.currentTimeMillis()));
        if (result == null) {
            throw new RedisSystemException("异步预扣结果不明，重试时须使用原尝试ID", null);
        }
        return new Reservation(requestId, SeckillReserveStatus.fromCode(result));
    }

    /** 扫描一个已知商品的到期任务。获取 ID 后还要调用 claim。 */
    public List<String> findDue(Long goodsId, long nowMillis, int limit) {
        validateTime(nowMillis);
        Assert.isTrue(limit > 0 && limit <= 500, "扫描条数必须在1到500之间");
        Set<String> ids = redis.opsForZSet().rangeByScore(
                RedisKeys.seckillPublishDue(goodsId), 0, nowMillis, 0, limit);
        return ids == null ? Collections.emptyList() : new ArrayList<>(ids);
    }

    /** 到期后原子领取。仅领取成功的调用者可以尝试发送，租约到期后可重领。 */
    public PublishAttempt claim(Long goodsId, String requestId, long nowMillis, long leaseUntilMillis) {
        validateTime(nowMillis);
        validateTime(leaseUntilMillis);
        Assert.isTrue(leaseUntilMillis > nowMillis, "租约到期时间必须晚于当前时间");
        List<?> claimed = execute(goodsId, requestId, "claim", 0, nowMillis, Long.toString(leaseUntilMillis));
        if (claimed.isEmpty()) {
            return null;
        }
        return new PublishAttempt(requestId, Long.valueOf(claimed.get(0).toString()), goodsId,
                Long.parseLong(claimed.get(1).toString()), Integer.parseInt(claimed.get(2).toString()));
    }

    /** 收到 ACK 且消息未被退回后调用。发送完成不会确认 Redis 预扣。 */
    public boolean markPublished(PublishAttempt attempt) {
        return finish(attempt, "ack", 0, "");
    }

    public boolean scheduleRetry(PublishAttempt attempt, long nextAttemptAtMillis, String reason) {
        validateTime(nextAttemptAtMillis);
        return finish(attempt, "retry", nextAttemptAtMillis, shortReason(reason));
    }

    /** 停止自动发送，保留原预扣及错误摘要，交给业务核对。 */
    public boolean markReviewRequired(PublishAttempt attempt, String reason) {
        return finish(attempt, "review", 0, shortReason(reason));
    }

    private boolean finish(PublishAttempt attempt, String operation, long time, String extra) {
        Assert.notNull(attempt, "发送轮次不能为空");
        Assert.isTrue(attempt.getAttempt() > 0, "发送轮次必须大于0");
        return !execute(attempt.getGoodsId(), attempt.getRequestId(), operation,
                attempt.getAttempt(), time, extra).isEmpty();
    }

    private List<?> execute(Long goodsId, String requestId, String operation, int attempt, long time, String extra) {
        validateId(requestId);
        List<?> result = redis.execute(taskScript, Arrays.asList(
                        RedisKeys.seckillReservations(goodsId), RedisKeys.seckillPublishDue(goodsId)),
                operation, requestId, Integer.toString(attempt), Long.toString(time), extra);
        if (result == null) {
            throw new RedisSystemException("发送任务状态更新结果不明", null);
        }
        return result;
    }

    private static void validateId(String id) {
        Assert.isTrue(id != null && id.matches("[0-9a-f]{32}"), "请求ID必须是32位小写十六进制字符");
    }

    private static void validateTime(long millis) {
        Assert.isTrue(millis >= 0 && millis <= 9_007_199_254_740_991L, "毫秒时间超出Redis精确整数范围");
    }

    private static String shortReason(String reason) {
        if (reason == null) {
            return "";
        }
        int count = Math.min(reason.codePointCount(0, reason.length()), 255);
        return reason.substring(0, reason.offsetByCodePoints(0, count));
    }

    @Value
    public static class Reservation {
        String requestId;
        SeckillReserveStatus status;
    }

    @Value
    public static class PublishAttempt {
        String requestId;
        Long userId;
        Long goodsId;
        long reservedAtMillis;
        int attempt;

        /** 一条请求只对应一条下单消息。重发沿用此 ID。 */
        public String getMessageId() {
            return requestId;
        }
    }
}
