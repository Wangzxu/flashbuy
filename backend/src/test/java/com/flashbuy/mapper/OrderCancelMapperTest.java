package com.flashbuy.mapper;

import com.flashbuy.common.OrderStatus;
import com.flashbuy.entity.OrderInfo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 使用真实 XML 和隔离 H2，验证取消订单所需的 Mapper 及其事务组合。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:seckill-mapper;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class OrderCancelMapperTest {

    private static final Long GOODS_ID = 3000000000L;

    @Autowired private OrderMapper orderMapper;
    @Autowired private GoodsMapper goodsMapper;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    void lockingQueryOnlyReadsOwnedOrder() {
        OrderInfo order = createOrder(OrderStatus.UNPAID);
        new TransactionTemplate(transactionManager).execute(status -> {
            OrderInfo locked = orderMapper.selectOrderForUpdate(order.getId(), 1L);
            assertThat(locked.getId()).isEqualTo(order.getId());
            assertThat(locked.getUserId()).isEqualTo(1L);
            assertThat(locked.getGoodsId()).isEqualTo(GOODS_ID);
            assertThat(locked.getGoodsCount()).isEqualTo(1);
            assertThat(locked.getGoodsPrice()).isEqualByComparingTo("19.90");
            assertThat(locked.getStatus()).isEqualTo(OrderStatus.UNPAID.getCode());
            assertThat(orderMapper.selectOrderForUpdate(order.getId(), 2L)).isNull();
            assertThat(orderMapper.selectOrderForUpdate(999L, 1L)).isNull();
            return null;
        });
    }

    @Test
    void onlyOwnerCanCloseUnpaidOrderAndOnlyOnce() {
        OrderInfo unpaid = createOrder(OrderStatus.UNPAID);
        OrderInfo paid = createOrder(OrderStatus.PAID);
        OrderInfo closed = createOrder(OrderStatus.CLOSED);

        assertThat(orderMapper.closeUnpaidOrder(unpaid.getId(), 2L)).isZero();
        assertThat(orderMapper.closeUnpaidOrder(999L, 1L)).isZero();
        assertThat(orderMapper.closeUnpaidOrder(paid.getId(), 1L)).isZero();
        assertThat(orderMapper.closeUnpaidOrder(closed.getId(), 1L)).isZero();
        assertThat(orderMapper.closeUnpaidOrder(unpaid.getId(), 1L)).isEqualTo(1);
        assertThat(orderMapper.closeUnpaidOrder(unpaid.getId(), 1L)).isZero();
        assertThat(orderMapper.selectOrderByIdAndUserId(unpaid.getId(), 1L).getStatus())
                .isEqualTo(OrderStatus.CLOSED.getCode());
        assertThat(orderMapper.selectOrderByIdAndUserId(paid.getId(), 1L).getStatus())
                .isEqualTo(OrderStatus.PAID.getCode());
    }

    @Test
    void restoresPositiveQuantityOnlyToSeckillStock() {
        assertThat(goodsMapper.restoreStock(GOODS_ID, 3)).isEqualTo(1);
        assertThat(goodsMapper.restoreStock(GOODS_ID, 0)).isZero();
        assertThat(goodsMapper.restoreStock(GOODS_ID, -1)).isZero();
        assertThat(goodsMapper.restoreStock(GOODS_ID, null)).isZero();
        assertThat(goodsMapper.restoreStock(999L, 1)).isZero();
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(5);
        assertThat(goodsMapper.selectGoodsBaseById(GOODS_ID).getGoodsStock()).isEqualTo(100);
    }

    @Test
    void closingOrderAndRestoringStockRollBackTogether() {
        OrderInfo order = createOrder(OrderStatus.UNPAID);
        IllegalStateException failure = new IllegalStateException("模拟恢复库存后的失败");

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).execute(status -> {
            OrderInfo locked = orderMapper.selectOrderForUpdate(order.getId(), 1L);
            assertThat(orderMapper.closeUnpaidOrder(order.getId(), 1L)).isEqualTo(1);
            assertThat(goodsMapper.restoreStock(locked.getGoodsId(), locked.getGoodsCount())).isEqualTo(1);
            throw failure;
        })).isSameAs(failure);

        assertThat(orderMapper.selectOrderByIdAndUserId(order.getId(), 1L).getStatus())
                .isEqualTo(OrderStatus.UNPAID.getCode());
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(2);
    }

    @Test
    void concurrentTransactionsCloseAndRestoreOnlyOnce() throws Exception {
        OrderInfo order = createOrder(OrderStatus.UNPAID);
        int requests = 16;
        ExecutorService executor = Executors.newFixedThreadPool(requests);
        CountDownLatch ready = new CountDownLatch(requests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < requests; index++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待并发启动超时");
                    }
                    return new TransactionTemplate(transactionManager).execute(status -> {
                        OrderInfo locked = orderMapper.selectOrderForUpdate(order.getId(), 1L);
                        if (locked.getStatus() == OrderStatus.CLOSED.getCode()) {
                            return 0;
                        }
                        int changed = orderMapper.closeUnpaidOrder(order.getId(), 1L);
                        if (changed == 1) {
                            assertThat(goodsMapper.restoreStock(locked.getGoodsId(), locked.getGoodsCount()))
                                    .isEqualTo(1);
                        }
                        return changed;
                    });
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int closed = 0;
            for (Future<Integer> future : futures) {
                closed += future.get(10, TimeUnit.SECONDS);
            }
            assertThat(closed).isEqualTo(1);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(orderMapper.selectOrderByIdAndUserId(order.getId(), 1L).getStatus())
                .isEqualTo(OrderStatus.CLOSED.getCode());
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(3);
    }

    private OrderInfo createOrder(OrderStatus status) {
        OrderInfo order = new OrderInfo();
        order.setUserId(1L);
        order.setGoodsId(GOODS_ID);
        order.setGoodsName("测试订单");
        order.setGoodsCount(1);
        order.setGoodsPrice(new BigDecimal("19.90"));
        order.setStatus(status.getCode());
        order.setCreateTime(LocalDateTime.now());
        orderMapper.insertOrder(order);
        return order;
    }
}
