package com.flashbuy.service;

import com.flashbuy.common.RedisKeys;
import com.flashbuy.common.SeckillReserveStatus;
import com.flashbuy.entity.MiaoshaOrder;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.exception.SeckillException;
import com.flashbuy.mapper.MiaoshaOrderMapper;
import com.flashbuy.mapper.OrderMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 仅在指定独立测试Redis端口时启用；MySQL部分使用隔离H2。 */
@EnabledIfEnvironmentVariable(named = "FLASHBUY_REDIS_TEST_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:seckill-stock-redis;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.redis.host=127.0.0.1",
        "spring.redis.port=${FLASHBUY_REDIS_TEST_PORT:6379}",
        "spring.redis.database=0", "spring.redis.password="
})
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class SeckillStockRedisIntegrationTest {

    private static final Long GOODS_ID = 3000000000L;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired private SeckillWarmupService warmup;
    @Autowired private SeckillStockService stock;
    @Autowired private StringRedisTemplate redis;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OrderMapper orders;
    @Autowired private MiaoshaOrderMapper purchases;

    private List<String> keys() {
        return Arrays.asList(RedisKeys.seckillStock(GOODS_ID),
                RedisKeys.seckillActivity(GOODS_ID), RedisKeys.seckillReservations(GOODS_ID));
    }

    @BeforeEach
    void prepare() {
        redis.delete(keys());
        LocalDateTime now = LocalDateTime.now(ZONE);
        jdbc.update("UPDATE miaosha_goods SET stock_count = 5, start_date = ?, end_date = ?",
                now.minusHours(1), now.plusHours(1));
    }

    @AfterEach
    void clearOwnedKeys() {
        redis.delete(keys());
    }

    @Test
    void warmupPublishesTimesAndZeroStockIsValid() {
        jdbc.update("UPDATE miaosha_goods SET stock_count = 0");
        warmup.warmup(GOODS_ID);

        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("0");
        assertThat(redis.opsForHash().get(keys().get(1), "ready")).isEqualTo("1");
        assertThat(redis.opsForHash().get(keys().get(1), "startAt"))
                .isNotNull().isInstanceOf(String.class);
        assertThat(redis.opsForHash().get(keys().get(2), "_init")).isEqualTo("1");
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.SOLD_OUT);
    }

    @Test
    void invalidTimeIntervalDoesNotClaimRedisInitialization() {
        jdbc.update("UPDATE miaosha_goods SET end_date = start_date");
        assertThatThrownBy(() -> warmup.warmup(GOODS_ID)).isInstanceOf(SeckillException.class);
        for (String key : keys()) {
            assertThat(redis.hasKey(key)).isFalse();
        }
    }

    @Test
    void repeatedWarmupDoesNotResetReservedInventory() {
        warmup.warmup(GOODS_ID);
        String request = requestId();
        assertThat(stock.reserve(1L, GOODS_ID, request)).isEqualTo(SeckillReserveStatus.SUCCESS);

        assertThatThrownBy(() -> warmup.warmup(GOODS_ID)).isInstanceOf(IllegalStateException.class);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
        assertThat(redis.opsForHash().get(keys().get(2), "user:1")).isEqualTo(request);
        assertThat(redis.opsForHash().get(keys().get(2), "state:" + request)).isEqualTo("PENDING");
    }

    @Test
    void partialInitializationRejectsReservations() {
        assertThat(redis.execute(script("seckill-warmup-claim.lua"), keys())).isEqualTo(1L);
        assertThat(redis.execute(script("seckill-warmup-claim.lua"), keys())).isZero();
        redis.opsForValue().set(keys().get(0), "5");
        redis.opsForHash().put(keys().get(2), "_init", "1");

        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.NOT_READY);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
        assertThat(redis.opsForHash().hasKey(keys().get(2), "user:1")).isFalse();
    }

    @Test
    void concurrentDifferentUsersOnlyReserveFiveItems() throws Exception {
        warmup.warmup(GOODS_ID);
        List<SeckillReserveStatus> results = concurrentReservations(false, false);
        assertThat(results.stream().filter(result -> result == SeckillReserveStatus.SUCCESS).count()).isEqualTo(5);
        assertThat(results.stream().filter(result -> result == SeckillReserveStatus.SOLD_OUT).count()).isEqualTo(15);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("0");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_info", Integer.class)).isZero();
    }

    @Test
    void concurrentRequestsForOneUserOnlyReserveOneItem() throws Exception {
        warmup.warmup(GOODS_ID);
        List<SeckillReserveStatus> results = concurrentReservations(true, false);
        assertThat(results.stream().filter(result -> result == SeckillReserveStatus.SUCCESS).count()).isEqualTo(1);
        assertThat(results.stream().filter(result -> result == SeckillReserveStatus.USER_ALREADY_RESERVED).count()).isEqualTo(19);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
    }

    @Test
    void sameRequestRetriesReturnExistingReservationWithoutDecrement() throws Exception {
        warmup.warmup(GOODS_ID);
        List<SeckillReserveStatus> results = concurrentReservations(true, true);
        assertThat(results.stream().filter(result -> result == SeckillReserveStatus.SUCCESS).count()).isEqualTo(1);
        assertThat(results.stream().filter(result -> result == SeckillReserveStatus.REQUEST_ALREADY_RESERVED).count()).isEqualTo(19);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
    }

    @Test
    void historicalClosedOrderStillBlocksAnotherPurchase() {
        OrderInfo order = new OrderInfo();
        order.setUserId(1L); order.setGoodsId(GOODS_ID); order.setGoodsName("历史订单");
        order.setGoodsCount(1); order.setGoodsPrice(new BigDecimal("19.90"));
        order.setStatus(2); order.setCreateTime(LocalDateTime.now(ZONE));
        orders.insertOrder(order);
        MiaoshaOrder purchase = new MiaoshaOrder();
        purchase.setUserId(1L); purchase.setGoodsId(GOODS_ID); purchase.setOrderId(order.getId());
        purchases.insertMiaoshaOrder(purchase);

        warmup.warmup(GOODS_ID);

        assertThat(redis.opsForHash().get(keys().get(2), "user:1")).isEqualTo("history:" + order.getId());
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.USER_ALREADY_RESERVED);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
    }

    @Test
    void activityTimeBoundsAreRespected() {
        LocalDateTime now = LocalDateTime.now(ZONE);
        jdbc.update("UPDATE miaosha_goods SET start_date = ?, end_date = ?", now.plusHours(1), now.plusHours(2));
        warmup.warmup(GOODS_ID);
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.NOT_STARTED);

        long start = Long.parseLong((String) redis.opsForHash().get(keys().get(1), "startAt"));
        long end = Long.parseLong((String) redis.opsForHash().get(keys().get(1), "endAt"));
        assertThat(redis.execute(script("seckill-reserve.lua"), keys(), "1", requestId(), Long.toString(end)))
                .isEqualTo(SeckillReserveStatus.ENDED.getCode());
        assertThat(redis.execute(script("seckill-reserve.lua"), keys(), "1", requestId(), Long.toString(start)))
                .isEqualTo(SeckillReserveStatus.SUCCESS.getCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "bad", "1.5", "05", "2147483648", "9223372036854775807"})
    void malformedStockStopsBeforeWriting(String value) {
        warmup.warmup(GOODS_ID);
        redis.opsForValue().set(keys().get(0), value);
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.NOT_READY);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo(value);
        assertThat(redis.opsForHash().hasKey(keys().get(2), "user:1")).isFalse();
    }

    @Test
    void wrongRedisTypeStopsBeforeWriting() {
        warmup.warmup(GOODS_ID);
        redis.opsForValue().set(keys().get(1), "wrong-type");
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.NOT_READY);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
    }

    @Test
    void finishedRequestCannotReserveAgain() {
        warmup.warmup(GOODS_ID);
        String oldRequest = requestId();
        redis.opsForHash().put(keys().get(2), "owner:" + oldRequest, "1");
        redis.opsForHash().put(keys().get(2), "state:" + oldRequest, "RELEASED");
        assertThat(stock.reserve(1L, GOODS_ID, oldRequest)).isEqualTo(SeckillReserveStatus.REQUEST_FINISHED);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.SUCCESS);
    }

    @Test
    void invalidJavaAndLuaArgumentsDoNotChangeStock() {
        warmup.warmup(GOODS_ID);
        assertThatThrownBy(() -> stock.reserve(0L, GOODS_ID, requestId())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> stock.reserve(1L, 0L, requestId())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> stock.reserve(1L, GOODS_ID, "bad")).isInstanceOf(IllegalArgumentException.class);
        assertThat(redis.execute(script("seckill-reserve.lua"), keys(), "bad", requestId(), "1"))
                .isEqualTo(SeckillReserveStatus.INVALID_ARGUMENT.getCode());
        assertThat(redis.execute(script("seckill-reserve.lua"), keys(), "1", requestId()))
                .isEqualTo(SeckillReserveStatus.INVALID_ARGUMENT.getCode());
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
    }

    private List<SeckillReserveStatus> concurrentReservations(boolean sameUser, boolean sameRequest) throws Exception {
        int count = 20;
        ExecutorService executor = Executors.newFixedThreadPool(count);
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<SeckillReserveStatus>> futures = new ArrayList<>();
        String sharedRequest = requestId();
        try {
            for (int index = 0; index < count; index++) {
                final long userId = sameUser ? 1 : index + 1;
                final String request = sameRequest ? sharedRequest : requestId();
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待并发启动超时");
                    }
                    return stock.reserve(userId, GOODS_ID, request);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<SeckillReserveStatus> results = new ArrayList<>();
            for (Future<SeckillReserveStatus> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private DefaultRedisScript<Long> script(String file) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/" + file));
        script.setResultType(Long.class);
        return script;
    }

    private String requestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
