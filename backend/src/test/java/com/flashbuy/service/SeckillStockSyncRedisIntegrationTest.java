package com.flashbuy.service;

import com.flashbuy.common.SeckillStockMutationStatus;
import com.flashbuy.common.RedisKeys;
import com.flashbuy.config.SeckillStockRetryJob;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.entity.SeckillStockSyncTask;
import com.flashbuy.entity.SeckillTxContext;
import com.flashbuy.exception.SeckillException;
import com.flashbuy.mapper.MiaoshaOrderMapper;
import com.flashbuy.mapper.OrderMapper;
import com.flashbuy.mapper.SeckillStockSyncTaskMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.transaction.support.TransactionSynchronization;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.flashbuy.common.SeckillStockMutationStatus.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 独立真实Redis和隔离H2，检验确认/释放持久重试及事务边界。 */
@EnabledIfEnvironmentVariable(named = "FLASHBUY_REDIS_TEST_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:seckill-sync;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.redis.host=127.0.0.1", "spring.redis.port=${FLASHBUY_REDIS_TEST_PORT:6379}",
        "spring.redis.database=0", "spring.redis.password="
})
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class SeckillStockSyncRedisIntegrationTest {
    private static final Long GOODS = 3000000000L;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    @Autowired private SeckillOrderService seckill;
    @Autowired private SeckillWarmupService warmup;
    @Autowired private SeckillStockSyncService sync;
    @Autowired private OrderMapper orders;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StringRedisTemplate redis;
    @SpyBean private SeckillStockService stock;
    @SpyBean private SeckillStockSyncTaskMapper tasks;
    @SpyBean private MiaoshaOrderMapper purchases;
    @SpyBean private MiaoshaService database;
    @SpyBean private SeckillReleaseTaskService releaseTasks;

    @BeforeEach
    void prepare() {
        reset(stock, tasks, purchases, database, releaseTasks);
        redis.delete(Arrays.asList(stockKey(), RedisKeys.seckillActivity(GOODS), reservations()));
        LocalDateTime now = LocalDateTime.now(ZONE);
        jdbc.update("UPDATE miaosha_goods SET stock_count=5, start_date=?, end_date=?",
                now.minusHours(1), now.plusHours(1));
        warmup.warmup(GOODS);
    }

    @AfterEach
    void cleanup() {
        redis.delete(Arrays.asList(stockKey(), RedisKeys.seckillActivity(GOODS), reservations()));
    }

    @Test
    void confirmFailureKeepsOrderAndBacksOffFiveThenTenSecondsBeforeRetry() {
        doThrow(new RedisConnectionFailureException("confirm unavailable"))
                .when(stock).confirm(anyLong(), anyLong(), anyString(), anyLong());
        LocalDateTime before = LocalDateTime.now(ZONE);
        long orderId = seckill.createOrder(1L, GOODS).getOrderId();
        String request = orders.selectOrderByIdAndUserId(orderId, 1L).getRequestId();
        assertTask(request, "CONFIRM", 0, 1);
        assertNextBetween(request, before.plusSeconds(5), LocalDateTime.now(ZONE).plusSeconds(5));
        assertStocks(4);
        new SeckillStockRetryJob(tasks, sync).retryPending();
        assertTask(request, "CONFIRM", 0, 1);

        forceDue(request);
        before = LocalDateTime.now(ZONE);
        new SeckillStockRetryJob(tasks, sync).retryPending();
        assertTask(request, "CONFIRM", 0, 2);
        assertNextBetween(request, before.plusSeconds(10), LocalDateTime.now(ZONE).plusSeconds(10));
        reset(stock);
        forceDue(request);
        new SeckillStockRetryJob(tasks, sync).retryPending();
        assertTask(request, "CONFIRM", 1, 3);
        assertThat(redis.opsForHash().get(reservations(), "state:" + request)).isEqualTo("CONFIRMED");
        assertStocks(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_info", Integer.class)).isEqualTo(1);
    }

    @Test
    void confirmedRedisButTaskUpdateRolledBackIsIdempotentOnRetry() {
        doThrow(new DataAccessResourceFailureException("mark done failed")).when(tasks).markDone(anyString());
        long id = seckill.createOrder(1L, GOODS).getOrderId();
        String request = orders.selectOrderByIdAndUserId(id, 1L).getRequestId();
        assertTask(request, "CONFIRM", 0, 0);
        assertThat(redis.opsForHash().get(reservations(), "state:" + request)).isEqualTo("CONFIRMED");
        reset(tasks);
        sync.sync(request);
        assertTask(request, "CONFIRM", 1, 1);
        assertStocks(4);
    }

    @Test
    void confirmTaskInsertFailureRollsBackOrderAndSchedulesRelease() {
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("confirm task insert failed");
        doThrow(failure).when(tasks).insertConfirmTask(any());
        assertThatThrownBy(() -> seckill.createOrder(1L, GOODS)).isSameAs(failure);
        String request = onlyRequest();
        assertTask(request, "RELEASE", 1, 1);
        assertStocks(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_info", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM miaosha_order", Integer.class)).isZero();
    }

    @Test
    void rollbackAndReleaseFailurePreserveOriginalErrorAndDurableRetry() {
        DataAccessResourceFailureException failure = failDatabaseInsert();
        doThrow(new RedisConnectionFailureException("release unavailable")).when(stock).release(anyLong(), anyLong(), anyString());
        assertThatThrownBy(() -> seckill.createOrder(1L, GOODS)).isSameAs(failure);
        String request = onlyRequest();
        assertTask(request, "RELEASE", 0, 1);
        assertThat(redis.opsForValue().get(stockKey())).isEqualTo("4");
        assertThat(jdbc.queryForObject("SELECT stock_count FROM miaosha_goods", Integer.class)).isEqualTo(5);
        reset(stock);
        forceDue(request);
        new SeckillStockRetryJob(tasks, sync).retryPending();
        assertTask(request, "RELEASE", 1, 2);
        assertStocks(5);
        assertThat(redis.opsForHash().get(reservations(), "state:" + request)).isEqualTo("RELEASED");
        assertThat(redis.opsForHash().hasKey(reservations(), "user:1")).isFalse();
    }

    @Test
    void releasedRedisButTaskUpdateFailedDoesNotRestoreTwice() {
        DataAccessResourceFailureException original = failDatabaseInsert();
        doThrow(new DataAccessResourceFailureException("release completion failed")).when(tasks).markDone(anyString());
        assertThatThrownBy(() -> seckill.createOrder(1L, GOODS)).isSameAs(original);
        String request = onlyRequest();
        assertTask(request, "RELEASE", 0, 0);
        assertStocks(5);
        reset(tasks);
        sync.sync(request);
        assertTask(request, "RELEASE", 1, 1);
        assertStocks(5);
    }

    @Test
    void unknownTransactionOutcomeDoesNotScheduleRelease() {
        doThrow(new IllegalStateException("unknown completion"))
                .when(database).seckill(anyLong(), anyLong(), anyString(), any(SeckillTxContext.class));
        assertThatThrownBy(() -> seckill.createOrder(1L, GOODS)).hasMessage("unknown completion");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seckill_stock_sync_task", Integer.class)).isZero();
        assertThat(redis.opsForValue().get(stockKey())).isEqualTo("4");
        verify(stock, never()).release(anyLong(), anyLong(), anyString());
    }

    @Test
    void ambiguousReserveDoesNotCreateUnsafeReleaseTask() {
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new RedisConnectionFailureException("response lost after reserve");
        }).when(stock).reserve(anyLong(), anyLong(), anyString());
        assertThatThrownBy(() -> seckill.createOrder(1L, GOODS)).isInstanceOf(SeckillException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seckill_stock_sync_task", Integer.class)).isZero();
        assertThat(redis.opsForValue().get(stockKey())).isEqualTo("4");
        verify(stock, never()).release(anyLong(), anyLong(), anyString());
    }

    @Test
    void conflictStopsAutomaticRetry() {
        doReturn(STATE_CONFLICT).when(stock).confirm(anyLong(), anyLong(), anyString(), anyLong());
        long orderId = seckill.createOrder(1L, GOODS).getOrderId();
        String request = orders.selectOrderByIdAndUserId(orderId, 1L).getRequestId();
        assertTask(request, "CONFIRM", 2, 1);
        forceDue(request);
        new SeckillStockRetryJob(tasks, sync).retryPending();
        assertTask(request, "CONFIRM", 2, 1);
    }

    @Test
    void releaseTaskRequiresKnownRollbackAndNeverOverwritesConfirmTask() {
        long orderId = seckill.createOrder(1L, GOODS).getOrderId();
        String request = orders.selectOrderByIdAndUserId(orderId, 1L).getRequestId();
        assertThatThrownBy(() -> releaseTasks.createAfterRollback(1L, GOODS, request, new SeckillTxContext()))
                .isInstanceOf(IllegalStateException.class);
        SeckillTxContext rolledBack = new SeckillTxContext();
        rolledBack.setCompletionStatus(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThatThrownBy(() -> releaseTasks.createAfterRollback(1L, GOODS, request, rolledBack))
                .isInstanceOf(IllegalStateException.class);
        assertTask(request, "CONFIRM", 1, 1);
        assertStocks(4);
    }

    @Test
    void concurrentRetryOnlyConfirmsOnce() throws Exception {
        doReturn(NOT_READY).when(stock).confirm(anyLong(), anyLong(), anyString(), anyLong());
        long orderId = seckill.createOrder(1L, GOODS).getOrderId();
        String request = orders.selectOrderByIdAndUserId(orderId, 1L).getRequestId();
        reset(stock);
        ExecutorService executor = Executors.newFixedThreadPool(20);
        CountDownLatch ready = new CountDownLatch(20), start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 20; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("并发等待超时");
                    sync.sync(request);
                    return null;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> future : futures) future.get(15, TimeUnit.SECONDS);
        } finally {
            start.countDown(); executor.shutdownNow(); executor.awaitTermination(5, TimeUnit.SECONDS);
        }
        verify(stock, times(1)).confirm(1L, GOODS, request, orderId);
        assertTask(request, "CONFIRM", 1, 2);
        assertStocks(4);
    }

    @Test
    void releaseTaskPersistenceFailureFallsBackWithoutHidingOriginalFailure() {
        DataAccessResourceFailureException original = failDatabaseInsert();
        DataAccessResourceFailureException taskFailure = new DataAccessResourceFailureException("release task storage failed");
        doThrow(taskFailure).when(tasks).insertReleaseTaskIfAbsent(any());
        assertThatThrownBy(() -> seckill.createOrder(1L, GOODS)).isSameAs(original);
        assertThat(original.getSuppressed()).contains(taskFailure);
        assertStocks(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seckill_stock_sync_task", Integer.class)).isZero();
    }

    @Test
    void releaseGuardConflictNeverFallsBackToDirectRelease() {
        DataAccessResourceFailureException original = failDatabaseInsert();
        doThrow(new IllegalStateException("unsafe task"))
                .when(releaseTasks).createAfterRollback(anyLong(), anyLong(), anyString(), any(SeckillTxContext.class));
        assertThatThrownBy(() -> seckill.createOrder(1L, GOODS)).isSameAs(original);
        verify(stock, never()).release(anyLong(), anyLong(), anyString());
        assertThat(redis.opsForValue().get(stockKey())).isEqualTo("4");
    }

    private DataAccessResourceFailureException failDatabaseInsert() {
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("purchase insert failed");
        doThrow(failure).when(purchases).insertMiaoshaOrder(any());
        return failure;
    }

    private String onlyRequest() {
        return jdbc.queryForObject("SELECT request_id FROM seckill_stock_sync_task", String.class);
    }

    private void assertTask(String request, String action, int status, int attempts) {
        assertThat(jdbc.queryForObject("SELECT action FROM seckill_stock_sync_task WHERE request_id=?", String.class, request))
                .isEqualTo(action);
        assertThat(jdbc.queryForObject("SELECT status FROM seckill_stock_sync_task WHERE request_id=?", Integer.class, request))
                .isEqualTo(status);
        assertThat(jdbc.queryForObject("SELECT attempts FROM seckill_stock_sync_task WHERE request_id=?", Integer.class, request))
                .isEqualTo(attempts);
    }

    private void assertNextBetween(String request, LocalDateTime from, LocalDateTime to) {
        LocalDateTime next = jdbc.queryForObject("SELECT next_attempt_at FROM seckill_stock_sync_task WHERE request_id=?",
                Timestamp.class, request).toLocalDateTime();
        assertThat(next).isBetween(from, to);
    }

    private void forceDue(String request) {
        jdbc.update("UPDATE seckill_stock_sync_task SET next_attempt_at=? WHERE request_id=?",
                LocalDateTime.now(ZONE).minusMinutes(1), request);
    }

    private void assertStocks(int expected) {
        assertThat(redis.opsForValue().get(stockKey())).isEqualTo(Integer.toString(expected));
        assertThat(jdbc.queryForObject("SELECT stock_count FROM miaosha_goods", Integer.class)).isEqualTo(expected);
    }

    private String stockKey() { return RedisKeys.seckillStock(GOODS); }
    private String reservations() { return RedisKeys.seckillReservations(GOODS); }
}
