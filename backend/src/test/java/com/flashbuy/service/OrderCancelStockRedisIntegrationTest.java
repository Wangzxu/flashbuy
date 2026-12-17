package com.flashbuy.service;

import com.flashbuy.common.RedisKeys;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.common.SeckillReserveStatus;
import com.flashbuy.common.SeckillStockMutationStatus;
import com.flashbuy.config.OrderCancelStockRetryJob;
import com.flashbuy.entity.MiaoshaOrder;
import com.flashbuy.entity.OrderCancelStockTask;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.exception.SeckillException;
import com.flashbuy.mapper.MiaoshaOrderMapper;
import com.flashbuy.mapper.OrderCancelStockTaskMapper;
import com.flashbuy.mapper.OrderMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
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

import static com.flashbuy.common.SeckillStockMutationStatus.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 真实Redis、事务代理、MyBatis和H2；只使用独立临时Redis，不连接业务MySQL。 */
@EnabledIfEnvironmentVariable(named = "FLASHBUY_REDIS_TEST_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:order-cancel-stock;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.redis.host=127.0.0.1", "spring.redis.port=${FLASHBUY_REDIS_TEST_PORT:6379}",
        "spring.redis.database=0", "spring.redis.password="
})
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class OrderCancelStockRedisIntegrationTest {
    private static final Long GOODS_ID = 3000000000L;
    @Autowired private SeckillWarmupService warmup;
    @Autowired private SeckillOrderService seckill;
    @Autowired private OrderService orders;
    @Autowired private OrderMapper orderMapper;
    @Autowired private MiaoshaOrderMapper purchases;
    @Autowired private OrderCancelStockSyncService sync;
    @Autowired private StringRedisTemplate redis;
    @Autowired private JdbcTemplate jdbc;
    @SpyBean private SeckillStockService stock;
    @SpyBean private OrderCancelStockTaskMapper tasks;

    private List<String> keys() {
        return Arrays.asList(RedisKeys.seckillStock(GOODS_ID), RedisKeys.seckillActivity(GOODS_ID),
                RedisKeys.seckillReservations(GOODS_ID));
    }

    @BeforeEach
    void prepare() {
        reset(stock, tasks);
        redis.delete(keys());
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        jdbc.update("UPDATE miaosha_goods SET stock_count = 5, start_date = ?, end_date = ?",
                now.minusHours(1), now.plusHours(1));
    }

    @AfterEach
    void cleanup() {
        redis.delete(keys());
    }

    @Test
    void cancellationRestoresBothStocksOnceAndRetainsPurchaseQualification() {
        warmup.warmup(GOODS_ID);
        long orderId = seckill.createOrder(1L, GOODS_ID).getOrderId();
        assertStocks(4);
        orders.deleteOrder(orderId, 1L);
        orders.deleteOrder(orderId, 1L);
        sync.sync(orderId);

        assertStocks(5);
        assertThat(orderMapper.selectOrderByIdAndUserId(orderId, 1L).getStatus()).isEqualTo(2);
        assertThat(purchases.selectMiaoshaOrder(1L, GOODS_ID)).isNotNull();
        assertTask(orderId, OrderCancelStockTask.DONE);
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.USER_ALREADY_RESERVED);
        assertThat(stock.restoreCancelledOrderStock(1L, GOODS_ID, orderId, 1)).isEqualTo(ALREADY_APPLIED);
        seckill.createOrder(2L, GOODS_ID);
        assertStocks(4);
    }

    @Test
    void concurrentCancellationOnlyRestoresOneItem() throws Exception {
        warmup.warmup(GOODS_ID);
        long orderId = seckill.createOrder(1L, GOODS_ID).getOrderId();
        concurrently(index -> orders.deleteOrder(orderId, 1L));
        assertStocks(5);
        assertTask(orderId, OrderCancelStockTask.DONE);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_cancel_stock_task", Integer.class)).isEqualTo(1);
    }

    @Test
    void concurrentOrdersAndCancellationKeepStockAndOrderCountsConsistent() throws Exception {
        for (long user = 3; user <= 12; user++) {
            jdbc.update("INSERT INTO miaosha_user (id) VALUES (?)", user);
        }
        warmup.warmup(GOODS_ID);
        long orderId = seckill.createOrder(1L, GOODS_ID).getOrderId();
        concurrently(index -> {
            if (index % 2 == 0) {
                orders.deleteOrder(orderId, 1L);
            } else {
                try {
                    seckill.createOrder(index / 2 + 2L, GOODS_ID);
                } catch (SeckillException exception) {
                    assertThat(exception.getStatus()).isEqualTo(ResultStatusOrder.STOCK_NOT_ENOUGH);
                }
            }
        });
        int active = jdbc.queryForObject("SELECT COUNT(*) FROM order_info WHERE status = 0", Integer.class);
        assertThat(active).isBetween(4, 5);
        assertStocks(5 - active);
        assertTask(orderId, OrderCancelStockTask.DONE);
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.USER_ALREADY_RESERVED);
    }

    @Test
    void taskInsertFailureRollsBackCancellationAndDoesNotTouchRedis() {
        warmup.warmup(GOODS_ID);
        long orderId = seckill.createOrder(1L, GOODS_ID).getOrderId();
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("task insert failed");
        doThrow(failure).when(tasks).insertTask(any());
        assertThatThrownBy(() -> orders.deleteOrder(orderId, 1L)).isSameAs(failure);
        assertStocks(4);
        assertThat(orderMapper.selectOrderByIdAndUserId(orderId, 1L).getStatus()).isZero();
        verify(stock, never()).restoreCancelledOrderStock(anyLong(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void redisFailureLeavesDurableTaskAndRetryJobCompletesIt() {
        warmup.warmup(GOODS_ID);
        long orderId = seckill.createOrder(1L, GOODS_ID).getOrderId();
        doThrow(new RedisConnectionFailureException("temporary failure")).doCallRealMethod()
                .when(stock).restoreCancelledOrderStock(1L, GOODS_ID, orderId, 1);
        orders.deleteOrder(orderId, 1L);
        assertTask(orderId, OrderCancelStockTask.PENDING);
        assertThat(orderMapper.selectOrderByIdAndUserId(orderId, 1L).getStatus()).isEqualTo(2);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
        assertThat(jdbc.queryForObject("SELECT stock_count FROM miaosha_goods", Integer.class)).isEqualTo(5);

        jdbc.update("UPDATE order_cancel_stock_task SET next_attempt_at = ?", LocalDateTime.now().minusMinutes(1));
        new OrderCancelStockRetryJob(tasks, sync).retryPending();
        assertStocks(5);
        assertTask(orderId, OrderCancelStockTask.DONE);
    }

    @Test
    void redisAppliedButTaskCompletionFailedDoesNotDoubleRestoreOnRetry() {
        warmup.warmup(GOODS_ID);
        long orderId = seckill.createOrder(1L, GOODS_ID).getOrderId();
        doThrow(new DataAccessResourceFailureException("completion failed"))
                .when(tasks).markDone(orderId);
        orders.deleteOrder(orderId, 1L);
        assertStocks(5);
        assertTask(orderId, OrderCancelStockTask.PENDING);
        reset(tasks);
        sync.sync(orderId);
        assertStocks(5);
        assertTask(orderId, OrderCancelStockTask.DONE);
    }

    @Test
    void pendingConfirmationCanBeCancelledAndLaterConfirmedWithoutStockChange() {
        warmup.warmup(GOODS_ID);
        doReturn(NOT_READY).when(stock).confirm(anyLong(), anyLong(), anyString(), anyLong());
        long orderId = seckill.createOrder(1L, GOODS_ID).getOrderId();
        String request = orderMapper.selectOrderByIdAndUserId(orderId, 1L).getRequestId();
        assertThat(redis.opsForHash().get(keys().get(2), "state:" + request)).isEqualTo("PENDING");
        orders.deleteOrder(orderId, 1L);
        doCallRealMethod().when(stock).confirm(anyLong(), anyLong(), anyString(), anyLong());
        assertThat(stock.confirm(1L, GOODS_ID, request, orderId)).isEqualTo(SUCCESS);
        assertStocks(5);
        assertThat(stock.release(1L, GOODS_ID, request)).isEqualTo(STATE_CONFLICT);
    }

    @Test
    void cancellationBeforeWarmupIsAlreadyIncludedAndNotAddedAgain() {
        OrderInfo order = new OrderInfo();
        order.setUserId(1L); order.setGoodsId(GOODS_ID); order.setGoodsName("旧版订单");
        order.setGoodsCount(1); order.setGoodsPrice(new BigDecimal("19.90"));
        order.setStatus(0); order.setCreateTime(LocalDateTime.now());
        orderMapper.insertOrder(order);
        jdbc.update("UPDATE miaosha_goods SET stock_count = 4");
        MiaoshaOrder purchase = new MiaoshaOrder();
        purchase.setUserId(1L); purchase.setGoodsId(GOODS_ID); purchase.setOrderId(order.getId());
        purchases.insertMiaoshaOrder(purchase);
        orders.deleteOrder(order.getId(), 1L);
        assertTask(order.getId(), OrderCancelStockTask.PENDING);

        warmup.warmup(GOODS_ID);
        sync.sync(order.getId());
        assertStocks(5);
        assertTask(order.getId(), OrderCancelStockTask.DONE);
        assertThat(stock.reserve(1L, GOODS_ID, requestId())).isEqualTo(SeckillReserveStatus.USER_ALREADY_RESERVED);
    }

    @Test
    void cancellationPayloadConflictIsBlockedForReviewWithoutStockChange() {
        warmup.warmup(GOODS_ID);
        long orderId = seckill.createOrder(1L, GOODS_ID).getOrderId();
        redis.opsForHash().put(keys().get(2), "cancelled:" + orderId, "2:1");
        orders.deleteOrder(orderId, 1L);
        assertTask(orderId, OrderCancelStockTask.BLOCKED);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("4");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.5", "2147483648"})
    void malformedRestoreQuantityDoesNotWrite(String count) {
        warmup.warmup(GOODS_ID);
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/seckill-cancel-stock.lua"));
        script.setResultType(Long.class);
        assertThat(redis.execute(script, keys(), "1", "1", count)).isEqualTo(INVALID_ARGUMENT.getCode());
        assertStocks(5);
        assertThat(redis.opsForHash().hasKey(keys().get(2), "cancelled:1")).isFalse();
    }

    @Test
    void stockOverflowIsRejectedBeforeRestoreMarkerIsWritten() {
        warmup.warmup(GOODS_ID);
        redis.opsForValue().set(keys().get(0), "2147483647");
        assertThat(stock.restoreCancelledOrderStock(1L, GOODS_ID, 1L, 1)).isEqualTo(NOT_READY);
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo("2147483647");
        assertThat(redis.opsForHash().hasKey(keys().get(2), "cancelled:1")).isFalse();
    }

    private void assertStocks(int expected) {
        assertThat(redis.opsForValue().get(keys().get(0))).isEqualTo(Integer.toString(expected));
        assertThat(jdbc.queryForObject("SELECT stock_count FROM miaosha_goods", Integer.class)).isEqualTo(expected);
    }

    private void assertTask(long orderId, int status) {
        assertThat(jdbc.queryForObject("SELECT status FROM order_cancel_stock_task WHERE order_id = ?",
                Integer.class, orderId)).isEqualTo(status);
    }

    private String requestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private void concurrently(java.util.function.IntConsumer operation) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(20);
        CountDownLatch ready = new CountDownLatch(20);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < 20; index++) {
                final int task = index;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("并发启动超时");
                    operation.accept(task);
                    return null;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> future : futures) future.get(20, TimeUnit.SECONDS);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
