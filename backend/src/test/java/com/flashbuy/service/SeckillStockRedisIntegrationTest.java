package com.flashbuy.service;

import com.flashbuy.common.RedisKeys;
import com.flashbuy.common.SeckillReserveStatus;
import com.flashbuy.common.SeckillStockMutationStatus;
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
import java.util.function.IntFunction;

import static com.flashbuy.common.SeckillStockMutationStatus.*;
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
    @Autowired private SeckillRedisOutbox outbox;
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
        redis.delete(RedisKeys.seckillPublishDue(GOODS_ID));
        LocalDateTime now = LocalDateTime.now(ZONE);
        jdbc.update("UPDATE miaosha_goods SET stock_count = 5, start_date = ?, end_date = ?",
                now.minusHours(1), now.plusHours(1));
    }

    @AfterEach
    void clearOwnedKeys() {
        redis.delete(keys());
        redis.delete(RedisKeys.seckillPublishDue(GOODS_ID));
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

    @Test
    void confirmIsIdempotentAndKeepsPurchaseQualification() {
        warmup.warmup(GOODS_ID);
        String request = requestId();
        assertThat(stock.reserve(1L, GOODS_ID, request)).isEqualTo(SeckillReserveStatus.SUCCESS);
        // 大于2^53的订单号也必须完整保留，Lua不能转成浮点数比较。
        long orderId = 9007199254740993L;
        assertThat(stock.confirm(1L, GOODS_ID, request, orderId)).isEqualTo(SUCCESS);
        assertThat(stock.confirm(1L, GOODS_ID, request, orderId)).isEqualTo(ALREADY_APPLIED);
        assertThat(stock.confirm(1L, GOODS_ID, request, orderId - 1)).isEqualTo(STATE_CONFLICT);
        assertThat(stock.release(1L, GOODS_ID, request)).isEqualTo(STATE_CONFLICT);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
        assertThat(redis.opsForHash().get(keys().get(2), "state:" + request)).isEqualTo("CONFIRMED");
        assertThat(redis.opsForHash().get(keys().get(2), "order:" + request)).isEqualTo(Long.toString(orderId));
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.USER_ALREADY_RESERVED);
    }

    @Test
    void releasedRequestCannotAffectNewReservationForSameUser() {
        warmup.warmup(GOODS_ID);
        String old = requestId();
        stock.reserve(1L, GOODS_ID, old);
        assertThat(stock.release(1L, GOODS_ID, old)).isEqualTo(SUCCESS);
        assertThat(stock.release(1L, GOODS_ID, old)).isEqualTo(ALREADY_APPLIED);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
        assertThat(redis.opsForHash().hasKey(keys().get(2), "user:1")).isFalse();
        assertThat(stock.reserve(1L, GOODS_ID, old)).isEqualTo(SeckillReserveStatus.REQUEST_FINISHED);
        String next = requestId();
        assertThat(stock.reserve(1L, GOODS_ID, next)).isEqualTo(SeckillReserveStatus.SUCCESS);
        assertThat(stock.release(1L, GOODS_ID, old)).isEqualTo(ALREADY_APPLIED);
        assertThat(stock.confirm(1L, GOODS_ID, old, 1L)).isEqualTo(STATE_CONFLICT);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
        assertThat(redis.opsForHash().get(keys().get(2), "user:1")).isEqualTo(next);
        assertThat(redis.opsForHash().get(keys().get(2), "state:" + old)).isEqualTo("RELEASED");
        assertThat(redis.opsForHash().get(keys().get(2), "owner:" + old)).isEqualTo("1");
    }

    @Test
    void anotherUserAndUnknownRequestCannotChangeStock() {
        warmup.warmup(GOODS_ID);
        String request = requestId();
        stock.reserve(1L, GOODS_ID, request);
        assertThat(stock.confirm(2L, GOODS_ID, request, 1L)).isEqualTo(OWNER_MISMATCH);
        assertThat(stock.release(2L, GOODS_ID, request)).isEqualTo(OWNER_MISMATCH);
        String missing = requestId();
        assertThat(stock.confirm(1L, GOODS_ID, missing, 1L)).isEqualTo(NOT_FOUND);
        assertThat(stock.release(1L, GOODS_ID, missing)).isEqualTo(NOT_FOUND);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
        assertThat(redis.opsForHash().get(keys().get(2), "state:" + request)).isEqualTo("PENDING");
    }

    @Test
    void concurrentReleaseRestoresExactlyOneItem() throws Exception {
        warmup.warmup(GOODS_ID);
        String request = requestId();
        stock.reserve(1L, GOODS_ID, request);
        List<SeckillStockMutationStatus> results = concurrently(index -> stock.release(1L, GOODS_ID, request));
        assertThat(results.stream().filter(status -> status == SUCCESS).count()).isEqualTo(1);
        assertThat(results.stream().filter(status -> status == ALREADY_APPLIED).count()).isEqualTo(19);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
    }

    @Test
    void concurrentConfirmOnlyWritesOnce() throws Exception {
        warmup.warmup(GOODS_ID);
        String request = requestId();
        stock.reserve(1L, GOODS_ID, request);
        List<SeckillStockMutationStatus> results = concurrently(index -> stock.confirm(1L, GOODS_ID, request, 10L));
        assertThat(results.stream().filter(status -> status == SUCCESS).count()).isEqualTo(1);
        assertThat(results.stream().filter(status -> status == ALREADY_APPLIED).count()).isEqualTo(19);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
        assertThat(redis.opsForHash().get(keys().get(2), "order:" + request)).isEqualTo("10");
    }

    @Test
    void concurrentConfirmAndReleaseProduceOnlyOneTerminalState() throws Exception {
        // 只检验状态互斥；业务不能在数据库提交结果不明时同时尝试这两个动作。
        warmup.warmup(GOODS_ID);
        String request = requestId();
        stock.reserve(1L, GOODS_ID, request);
        List<SeckillStockMutationStatus> results = concurrently(index -> index % 2 == 0
                ? stock.confirm(1L, GOODS_ID, request, 10L) : stock.release(1L, GOODS_ID, request));
        assertThat(results.stream().filter(status -> status == SUCCESS).count()).isEqualTo(1);
        assertThat(results.stream().filter(status -> status == ALREADY_APPLIED).count()).isEqualTo(9);
        assertThat(results.stream().filter(status -> status == STATE_CONFLICT).count()).isEqualTo(10);
        Object state = redis.opsForHash().get(keys().get(2), "state:" + request);
        if ("CONFIRMED".equals(state)) {
            assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
            assertThat(redis.opsForHash().get(keys().get(2), "user:1")).isEqualTo(request);
            assertThat(redis.opsForHash().get(keys().get(2), "order:" + request)).isEqualTo("10");
        } else {
            assertThat(state).isEqualTo("RELEASED");
            assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
            assertThat(redis.opsForHash().hasKey(keys().get(2), "user:1")).isFalse();
            assertThat(redis.opsForHash().hasKey(keys().get(2), "order:" + request)).isFalse();
        }
    }

    @Test
    void existingReservationsCanFinishAfterActivityEnds() {
        warmup.warmup(GOODS_ID);
        String confirmed = requestId();
        String released = requestId();
        stock.reserve(1L, GOODS_ID, confirmed);
        stock.reserve(2L, GOODS_ID, released);
        redis.opsForHash().put(keys().get(1), "endAt", "1");
        assertThat(stock.confirm(1L, GOODS_ID, confirmed, 1L)).isEqualTo(SUCCESS);
        assertThat(stock.release(2L, GOODS_ID, released)).isEqualTo(SUCCESS);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "bad", "1.5", "05", "2147483647", "9223372036854775807"})
    void releaseRejectsMalformedOrOverflowingStockBeforeAnyWrite(String value) {
        warmup.warmup(GOODS_ID);
        String request = requestId();
        stock.reserve(1L, GOODS_ID, request);
        redis.opsForValue().set(keys().get(0), value);
        assertThat(stock.release(1L, GOODS_ID, request)).isEqualTo(NOT_READY);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo(value);
        assertThat(redis.opsForHash().get(keys().get(2), "user:1")).isEqualTo(request);
        assertThat(redis.opsForHash().get(keys().get(2), "state:" + request)).isEqualTo("PENDING");
    }

    @ParameterizedTest
    @ValueSource(strings = {"type", "missing", "ready", "init", "owner", "created", "binding", "order", "state"})
    void incompleteCacheCannotBeConfirmedOrReleased(String damage) {
        warmup.warmup(GOODS_ID);
        String request = requestId();
        stock.reserve(1L, GOODS_ID, request);
        switch (damage) {
            case "type": redis.opsForValue().set(keys().get(1), "bad"); break;
            case "missing": redis.delete(keys().get(0)); break;
            case "ready": redis.opsForHash().put(keys().get(1), "ready", "0"); break;
            case "init": redis.opsForHash().delete(keys().get(2), "_init"); break;
            case "owner": redis.opsForHash().delete(keys().get(2), "owner:" + request); break;
            case "created": redis.opsForHash().delete(keys().get(2), "created:" + request); break;
            case "binding": redis.opsForHash().put(keys().get(2), "user:1", "another-request"); break;
            case "order": redis.opsForHash().put(keys().get(2), "order:" + request, "10"); break;
            case "state": redis.opsForHash().delete(keys().get(2), "state:" + request); break;
            default: throw new AssertionError(damage);
        }
        Object before = redis.opsForHash().entries(keys().get(2));
        assertThat(stock.confirm(1L, GOODS_ID, request, 1L)).isEqualTo(NOT_READY);
        assertThat(stock.release(1L, GOODS_ID, request)).isEqualTo(NOT_READY);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("missing".equals(damage) ? null : "4");
        assertThat(redis.opsForHash().entries(keys().get(2))).isEqualTo(before);
    }

    @Test
    void mutationsValidateJavaAndLuaArguments() {
        warmup.warmup(GOODS_ID);
        String request = requestId();
        assertThatThrownBy(() -> stock.confirm(1L, GOODS_ID, request, 0L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> stock.confirm(1L, GOODS_ID, request, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> stock.release(0L, GOODS_ID, request)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> stock.release(1L, GOODS_ID, "bad")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> stock.release(1L, 0L, request)).isInstanceOf(IllegalArgumentException.class);
        assertThat(redis.execute(script("seckill-confirm.lua"), keys(), "1", request, "0"))
                .isEqualTo(INVALID_ARGUMENT.getCode());
        assertThat(redis.execute(script("seckill-confirm.lua"), keys(), "bad", request, "1"))
                .isEqualTo(INVALID_ARGUMENT.getCode());
        assertThat(redis.execute(script("seckill-confirm.lua"), keys(), "1", request))
                .isEqualTo(INVALID_ARGUMENT.getCode());
        assertThat(redis.execute(script("seckill-release.lua"), keys(), "1", "bad"))
                .isEqualTo(INVALID_ARGUMENT.getCode());
        assertThat(redis.execute(script("seckill-release.lua"), keys(), "1", request, "extra"))
                .isEqualTo(INVALID_ARGUMENT.getCode());
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
    }

    @Test
    void asyncRetryReservesOnceAndKeepsStableTaskData() throws Exception {
        warmup.warmup(GOODS_ID);
        String clientRequestId = requestId();
        Long userId = Long.MAX_VALUE;
        long before = System.currentTimeMillis();
        List<SeckillRedisOutbox.Reservation> results =
                concurrently(index -> outbox.reserve(userId, GOODS_ID, clientRequestId));
        assertThat(results).filteredOn(r -> r.getStatus() == SeckillReserveStatus.SUCCESS).hasSize(1);
        assertThat(results).filteredOn(r -> r.getStatus() == SeckillReserveStatus.REQUEST_ALREADY_RESERVED).hasSize(19);
        String request = results.get(0).getRequestId();
        assertThat(results).allMatch(r -> request.equals(r.getRequestId()));
        long now = System.currentTimeMillis();
        assertThat(outbox.findDue(GOODS_ID, now, 10)).containsExactly(request);
        List<SeckillRedisOutbox.PublishAttempt> claims =
                concurrently(index -> outbox.claim(GOODS_ID, request, now, now + 30_000));
        List<SeckillRedisOutbox.PublishAttempt> acquired = new ArrayList<>(claims);
        acquired.removeIf(java.util.Objects::isNull);
        assertThat(acquired).hasSize(1);
        SeckillRedisOutbox.PublishAttempt claimed = acquired.get(0);
        assertThat(claimed.getUserId()).isEqualTo(userId);
        assertThat(claimed.getGoodsId()).isEqualTo(GOODS_ID);
        assertThat(claimed.getReservedAtMillis()).isBetween(before, now);
        assertThat(claimed.getMessageId()).isEqualTo(request);
        assertThat(outbox.markPublished(claimed)).isTrue();
        assertThat(outbox.findDue(GOODS_ID, now + 30_000, 10)).isEmpty();
        assertThat(outbox.reserve(userId, GOODS_ID, clientRequestId).getStatus())
                .isEqualTo(SeckillReserveStatus.REQUEST_ALREADY_RESERVED);
        assertThat(redis.opsForHash().get(keys().get(2), "state:" + request)).isEqualTo("PENDING");
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
    }

    @Test
    void asyncLeaseExpiryAndRetryRejectOldCallbacks() {
        warmup.warmup(GOODS_ID);
        String request = outbox.reserve(1L, GOODS_ID, requestId()).getRequestId();
        long now = System.currentTimeMillis();
        SeckillRedisOutbox.PublishAttempt first = outbox.claim(GOODS_ID, request, now, now + 1000);
        assertThat(outbox.claim(GOODS_ID, request, now + 999, now + 2000)).isNull();
        SeckillRedisOutbox.PublishAttempt second = outbox.claim(GOODS_ID, request, now + 1000, now + 2000);
        assertThat(second.getAttempt()).isEqualTo(2);
        assertThat(second.getMessageId()).isEqualTo(first.getMessageId());
        assertThat(second.getReservedAtMillis()).isEqualTo(first.getReservedAtMillis());
        assertThat(outbox.markPublished(first)).isFalse();
        assertThat(outbox.scheduleRetry(first, now + 5000, "迟到回调")).isFalse();
        assertThat(outbox.scheduleRetry(second, now + 6000, "发送超时")).isTrue();
        assertThat(outbox.findDue(GOODS_ID, now + 5999, 10)).isEmpty();
        assertThat(outbox.findDue(GOODS_ID, now + 6000, 10)).containsExactly(request);
        SeckillRedisOutbox.PublishAttempt third = outbox.claim(GOODS_ID, request, now + 6000, now + 7000);
        assertThat(outbox.markReviewRequired(third, "达到发送上限")).isTrue();
        assertThat(outbox.findDue(GOODS_ID, now + 9000, 10)).isEmpty();
        assertThat(outbox.markPublished(third)).isFalse();
        assertThat(redis.opsForHash().get(keys().get(2), "state:" + request)).isEqualTo("PENDING");
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
    }

    @Test
    void orderConfirmationAndReleaseStopPendingPublishRetries() {
        warmup.warmup(GOODS_ID);
        String confirmed = outbox.reserve(1L, GOODS_ID, requestId()).getRequestId();
        String released = outbox.reserve(2L, GOODS_ID, requestId()).getRequestId();
        long now = System.currentTimeMillis();
        SeckillRedisOutbox.PublishAttempt inFlight = outbox.claim(GOODS_ID, released, now, now + 1000);
        assertThat(stock.confirm(1L, GOODS_ID, confirmed, 12L)).isEqualTo(SUCCESS);
        assertThat(stock.release(2L, GOODS_ID, released)).isEqualTo(SUCCESS);
        assertThat(stock.release(2L, GOODS_ID, released)).isEqualTo(ALREADY_APPLIED);
        assertThat(outbox.scheduleRetry(inFlight, now + 2000, "迟到回调")).isFalse();
        assertThat(outbox.findDue(GOODS_ID, now + 2000, 10)).isEmpty();
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
    }

    @Test
    void invalidSendIndexCannotConsumeStockOrBeOverwrittenByWarmup() {
        String dueKey = RedisKeys.seckillPublishDue(GOODS_ID);
        redis.opsForValue().set(dueKey, "invalid");
        assertThatThrownBy(() -> warmup.warmup(GOODS_ID)).isInstanceOf(IllegalStateException.class);
        redis.delete(dueKey);
        warmup.warmup(GOODS_ID);
        redis.opsForValue().set(dueKey, "invalid");
        SeckillRedisOutbox.Reservation rejected = outbox.reserve(1L, GOODS_ID, requestId());
        assertThat(rejected.getStatus()).isEqualTo(SeckillReserveStatus.NOT_READY);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("5");
        assertThat(redis.opsForHash().hasKey(keys().get(2), "state:" + rejected.getRequestId())).isFalse();
    }

    @Test
    void clientAttemptIsScopedByUserAndGoods() {
        warmup.warmup(GOODS_ID);
        String clientRequestId = requestId();
        SeckillRedisOutbox.Reservation first = outbox.reserve(1L, GOODS_ID, clientRequestId);
        SeckillRedisOutbox.Reservation second = outbox.reserve(2L, GOODS_ID, clientRequestId);
        SeckillRedisOutbox.Reservation otherGoods = outbox.reserve(1L, GOODS_ID + 1, clientRequestId);
        assertThat(first.getStatus()).isEqualTo(SeckillReserveStatus.SUCCESS);
        assertThat(second.getStatus()).isEqualTo(SeckillReserveStatus.SUCCESS);
        assertThat(otherGoods.getStatus()).isEqualTo(SeckillReserveStatus.NOT_READY);
        assertThat(Arrays.asList(first.getRequestId(), second.getRequestId(), otherGoods.getRequestId()))
                .doesNotHaveDuplicates();
    }

    private List<SeckillReserveStatus> concurrentReservations(boolean sameUser, boolean sameRequest) throws Exception {
        String sharedRequest = requestId();
        return concurrently(index -> stock.reserve(sameUser ? 1L : index + 1L, GOODS_ID,
                sameRequest ? sharedRequest : requestId()));
    }

    private <T> List<T> concurrently(IntFunction<T> operation) throws Exception {
        int count = 20;
        ExecutorService executor = Executors.newFixedThreadPool(count);
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < count; index++) {
                final int taskIndex = index;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待并发启动超时");
                    }
                    return operation.apply(taskIndex);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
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
