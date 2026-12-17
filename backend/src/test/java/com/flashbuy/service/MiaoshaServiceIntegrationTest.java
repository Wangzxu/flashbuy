package com.flashbuy.service;

import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.entity.MiaoshaOrder;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.entity.SeckillTxContext;
import com.flashbuy.exception.SeckillException;
import com.flashbuy.mapper.GoodsMapper;
import com.flashbuy.mapper.MiaoshaOrderMapper;
import com.flashbuy.mapper.OrderMapper;
import com.flashbuy.vo.SeckillOrderVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.transaction.support.TransactionSynchronization;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

/** 使用真实 Service 事务代理、MyBatis 和隔离 H2 数据库验证失败回滚。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:seckill-service;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class MiaoshaServiceIntegrationTest {

    private static final Long GOODS_ID = 3000000000L;

    @Autowired private MiaoshaService service;
    @Autowired private GoodsMapper goodsMapper;
    @Autowired private JdbcTemplate jdbc;
    @SpyBean private OrderMapper orderMapper;
    @SpyBean private MiaoshaOrderMapper miaoshaOrderMapper;

    @BeforeEach
    void makeEventActive() {
        // MyBatis 的接口代理可能不被自动重置监听器识别，显式隔离每个测试的故障注入。
        reset(orderMapper, miaoshaOrderMapper);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("UPDATE miaosha_goods SET start_date = ?, end_date = ?",
                now.minusHours(1), now.plusHours(1));
    }

    @Test
    void successfulOrderUsesSeckillPriceAndGeneratedOrderId() {
        String requestId = requestId();
        SeckillTxContext context = new SeckillTxContext();
        SeckillOrderVo result = service.seckill(1L, GOODS_ID, requestId, context);

        assertThat(context.getCompletionStatus()).isEqualTo(TransactionSynchronization.STATUS_COMMITTED);
        assertThat(result.getOrderId()).isPositive();
        assertThat(orderMapper.selectOrderByRequestId(requestId).getId()).isEqualTo(result.getOrderId());
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT goods_price FROM order_info WHERE id = ?",
                BigDecimal.class, result.getOrderId())).isEqualByComparingTo("19.90");
        assertThat(jdbc.queryForObject("SELECT goods_count FROM order_info WHERE id = ?",
                Integer.class, result.getOrderId())).isEqualTo(1);
        assertThat(miaoshaOrderMapper.selectMiaoshaOrder(1L, GOODS_ID).getOrderId())
                .isEqualTo(result.getOrderId());
    }

    @Test
    void uniqueUserGoodsConflictReturnsRepeatAndRollsBackNewOrderAndStock() {
        Long originalOrderId = service.seckill(1L, GOODS_ID, requestId(), new SeckillTxContext()).getOrderId();
        // 模拟并发请求的初次快照未看到已提交购买记录；后续锁定查询仍走真实 SQL。
        doReturn(null).when(miaoshaOrderMapper).selectMiaoshaOrder(1L, GOODS_ID);

        String duplicateRequestId = requestId();
        SeckillTxContext context = new SeckillTxContext();
        assertThatThrownBy(() -> service.seckill(1L, GOODS_ID, duplicateRequestId, context))
                .isInstanceOfSatisfying(SeckillException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(ResultStatusOrder.REPEAT_SECKILL);
                    assertThat(error.getCause()).isInstanceOf(DuplicateKeyException.class);
                });

        assertThat(context.getCompletionStatus()).isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(orderMapper.selectOrderByRequestId(duplicateRequestId)).isNull();
        verify(miaoshaOrderMapper).selectMiaoshaOrderForUpdate(1L, GOODS_ID);
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(1);
        assertCounts(1, 1);
        assertThat(jdbc.queryForObject("SELECT order_id FROM miaosha_order", Long.class))
                .isEqualTo(originalOrderId);
    }

    @Test
    void orderDatabaseFailurePropagatesOriginalExceptionAndRollsBackStock() {
        DataAccessResourceFailureException failure =
                new DataAccessResourceFailureException("test database failure");
        doThrow(failure).when(orderMapper).insertOrder(any(OrderInfo.class));

        SeckillTxContext context = new SeckillTxContext();
        assertThatThrownBy(() -> service.seckill(1L, GOODS_ID, requestId(), context)).isSameAs(failure);
        assertThat(context.getCompletionStatus()).isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(2);
        assertCounts(0, 0);
    }

    @Test
    void unrelatedDuplicateKeyIsNotReportedAsRepeatPurchase() {
        DuplicateKeyException failure = new DuplicateKeyException("uk_order_id");
        doThrow(failure).when(miaoshaOrderMapper).insertMiaoshaOrder(any(MiaoshaOrder.class));

        SeckillTxContext context = new SeckillTxContext();
        assertThatThrownBy(() -> service.seckill(1L, GOODS_ID, requestId(), context)).isSameAs(failure);
        assertThat(context.getCompletionStatus()).isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
        verify(miaoshaOrderMapper).selectMiaoshaOrderForUpdate(1L, GOODS_ID);
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(2);
        assertCounts(0, 0);
    }

    @Test
    void failedConflictLookupPreservesBothFailuresAndRollsBack() {
        DuplicateKeyException original = new DuplicateKeyException("duplicate key");
        DataAccessResourceFailureException lookupFailure =
                new DataAccessResourceFailureException("lookup unavailable");
        doThrow(original).when(miaoshaOrderMapper).insertMiaoshaOrder(any(MiaoshaOrder.class));
        doThrow(lookupFailure).when(miaoshaOrderMapper).selectMiaoshaOrderForUpdate(1L, GOODS_ID);

        SeckillTxContext context = new SeckillTxContext();
        assertThatThrownBy(() -> service.seckill(1L, GOODS_ID, requestId(), context)).isSameAs(original);
        assertThat(context.getCompletionStatus()).isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(original.getSuppressed()).containsExactly(lookupFailure);
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(2);
        assertCounts(0, 0);
    }

    private void assertCounts(int orders, int purchases) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_info", Integer.class))
                .isEqualTo(orders);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM miaosha_order", Integer.class))
                .isEqualTo(purchases);
    }

    private String requestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
