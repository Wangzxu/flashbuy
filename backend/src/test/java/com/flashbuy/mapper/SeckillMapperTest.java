package com.flashbuy.mapper;

import com.flashbuy.common.OrderStatus;
import com.flashbuy.entity.Goods;
import com.flashbuy.entity.MiaoshaOrder;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.vo.GoodsVo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 通过真实 MyBatis XML 和隔离的 H2 数据库验证下单持久化行为。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:seckill-mapper;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class SeckillMapperTest {

    private static final Long GOODS_ID = 3000000000L;
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 14, 10, 30);

    @Autowired private GoodsMapper goodsMapper;
    @Autowired private OrderMapper orderMapper;
    @Autowired private MiaoshaOrderMapper miaoshaOrderMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    void readsLongGoodsIdAndExactDecimalPrices() {
        GoodsVo goods = goodsMapper.selectGoodsById(GOODS_ID);

        assertThat(goods.getId()).isEqualTo(GOODS_ID);
        assertThat(goods.getGoodsName()).isEqualTo("测试商品");
        assertThat(goods.getGoodsPrice()).isEqualByComparingTo("29.99");
        assertThat(goods.getMiaoshaPrice()).isEqualByComparingTo("19.90");
        assertThat(goods.getStockCount()).isEqualTo(2);
        assertThat(goods.getStartDate()).isEqualTo(LocalDateTime.of(2026, 12, 14, 0, 0));
        assertThat(goodsMapper.selectGoodsById(999L)).isNull();
    }

    @Test
    void decrementsOnlyAvailableSeckillStock() {
        assertThat(goodsMapper.reduceStock(GOODS_ID)).isEqualTo(1);
        assertThat(goodsMapper.reduceStock(GOODS_ID)).isEqualTo(1);
        assertThat(goodsMapper.reduceStock(GOODS_ID)).isZero();
        assertThat(goodsMapper.reduceStock(999L)).isZero();
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isZero();
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getGoodsStock()).isEqualTo(100);
    }

    @Test
    void insertsOrderWithGeneratedIdAndSnapshotFields() {
        OrderInfo order = newOrder(1L);
        assertThat(orderMapper.insertOrder(order)).isEqualTo(1);
        assertThat(order.getId()).isPositive();

        jdbc.queryForObject("SELECT * FROM order_info WHERE id = ?", (row, index) -> {
            assertThat(row.getLong("user_id")).isEqualTo(1L);
            assertThat(row.getLong("goods_id")).isEqualTo(GOODS_ID);
            assertThat(row.getString("goods_name")).isEqualTo("下单时的商品名称");
            assertThat(row.getInt("goods_count")).isEqualTo(1);
            assertThat(row.getBigDecimal("goods_price")).isEqualByComparingTo("19.90");
            assertThat(row.getInt("status")).isEqualTo(OrderStatus.UNPAID.getCode());
            assertThat(row.getTimestamp("create_time")).isEqualTo(Timestamp.valueOf(CREATED_AT));
            assertThat(row.getTimestamp("pay_time")).isNull();
            return row.getLong("id");
        }, order.getId());
    }

    @Test
    void requestIdIsPersistedAndAvailableThroughAllOrderQueries() {
        OrderInfo order = newOrder(1L);
        order.setRequestId("0123456789abcdef0123456789abcdef");
        orderMapper.insertOrder(order);

        OrderInfo loaded = orderMapper.selectOrderByRequestId(order.getRequestId());
        assertThat(loaded.getId()).isEqualTo(order.getId());
        assertThat(loaded.getRequestId()).isEqualTo(order.getRequestId());
        assertThat(loaded.getUserId()).isEqualTo(1L);
        assertThat(loaded.getGoodsId()).isEqualTo(GOODS_ID);
        assertThat(loaded.getGoodsName()).isEqualTo(order.getGoodsName());
        assertThat(loaded.getGoodsPrice()).isEqualByComparingTo("19.90");
        assertThat(orderMapper.selectOrderByIdAndUserId(order.getId(), 1L).getRequestId())
                .isEqualTo(order.getRequestId());
        assertThat(orderMapper.selectOrderPage(1L, 0, 10).get(0).getRequestId())
                .isEqualTo(order.getRequestId());
        new TransactionTemplate(transactionManager).execute(status -> {
            assertThat(orderMapper.selectOrderForUpdate(order.getId(), 1L).getRequestId())
                    .isEqualTo(order.getRequestId());
            return null;
        });
        assertThat(orderMapper.selectOrderByRequestId("ffffffffffffffffffffffffffffffff")).isNull();
    }

    @Test
    void requestIdUniqueConstraintPreventsAnotherOrderEvenForAnotherUser() {
        OrderInfo first = newOrder(1L);
        first.setRequestId("0123456789abcdef0123456789abcdef");
        orderMapper.insertOrder(first);
        OrderInfo duplicate = newOrder(2L);
        duplicate.setRequestId(first.getRequestId());

        assertThatThrownBy(() -> orderMapper.insertOrder(duplicate)).isInstanceOf(DuplicateKeyException.class);
        assertThat(orderMapper.selectOrderByRequestId(first.getRequestId()).getId()).isEqualTo(first.getId());
        assertThat(orderMapper.countOrdersByUserId(2L)).isZero();
    }

    @Test
    void multipleLegacyOrdersCanKeepNullRequestId() {
        OrderInfo first = newOrder(1L);
        OrderInfo second = newOrder(1L);
        orderMapper.insertOrder(first);
        orderMapper.insertOrder(second);

        assertThat(orderMapper.countOrdersByUserId(1L)).isEqualTo(2);
        assertThat(orderMapper.selectOrderByIdAndUserId(first.getId(), 1L).getRequestId()).isNull();
        assertThat(orderMapper.selectOrderByRequestId(null)).isNull();
    }

    @Test
    void rolledBackOrderDoesNotLeaveRequestIdOrStockDeduction() {
        String requestId = "0123456789abcdef0123456789abcdef";
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).execute(status -> {
            goodsMapper.reduceStock(GOODS_ID);
            OrderInfo order = newOrder(1L);
            order.setRequestId(requestId);
            orderMapper.insertOrder(order);
            throw new IllegalStateException("模拟事务回滚");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(orderMapper.selectOrderByRequestId(requestId)).isNull();
        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(2);
        OrderInfo retried = newOrder(1L);
        retried.setRequestId(requestId);
        assertThat(orderMapper.insertOrder(retried)).isEqualTo(1);
        assertThat(orderMapper.selectOrderByRequestId(requestId).getId()).isEqualTo(retried.getId());
    }

    @Test
    void findsPurchaseByBothUserAndGoodsAndFillsGeneratedId() {
        assertThat(miaoshaOrderMapper.selectMiaoshaOrder(1L, GOODS_ID)).isNull();
        OrderInfo order = newOrder(1L);
        orderMapper.insertOrder(order);
        MiaoshaOrder purchase = newPurchase(1L, GOODS_ID, order.getId());

        assertThat(miaoshaOrderMapper.insertMiaoshaOrder(purchase)).isEqualTo(1);
        assertThat(purchase.getId()).isPositive();
        MiaoshaOrder loaded = miaoshaOrderMapper.selectMiaoshaOrder(1L, GOODS_ID);
        assertThat(loaded.getId()).isEqualTo(purchase.getId());
        assertThat(loaded.getUserId()).isEqualTo(1L);
        assertThat(loaded.getGoodsId()).isEqualTo(GOODS_ID);
        assertThat(loaded.getOrderId()).isEqualTo(order.getId());
        assertThat(miaoshaOrderMapper.selectMiaoshaOrder(2L, GOODS_ID)).isNull();
        assertThat(miaoshaOrderMapper.selectMiaoshaOrder(1L, 999L)).isNull();
    }

    @Test
    void duplicateUserGoodsOrOrderIdPropagatesDatabaseException() {
        OrderInfo first = newOrder(1L);
        OrderInfo second = newOrder(1L);
        orderMapper.insertOrder(first);
        orderMapper.insertOrder(second);
        miaoshaOrderMapper.insertMiaoshaOrder(newPurchase(1L, GOODS_ID, first.getId()));

        assertThatThrownBy(() -> miaoshaOrderMapper.insertMiaoshaOrder(
                newPurchase(1L, GOODS_ID, second.getId())))
                .isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> miaoshaOrderMapper.insertMiaoshaOrder(
                newPurchase(2L, GOODS_ID, first.getId())))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void sharedTransactionRollsBackStockAndNewOrderOnDuplicatePurchase() {
        OrderInfo existing = newOrder(1L);
        orderMapper.insertOrder(existing);
        miaoshaOrderMapper.insertMiaoshaOrder(newPurchase(1L, GOODS_ID, existing.getId()));

        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> transaction.execute(status -> {
            assertThat(goodsMapper.reduceStock(GOODS_ID)).isEqualTo(1);
            OrderInfo duplicate = newOrder(1L);
            orderMapper.insertOrder(duplicate);
            miaoshaOrderMapper.insertMiaoshaOrder(newPurchase(1L, GOODS_ID, duplicate.getId()));
            return null;
        })).isInstanceOf(DuplicateKeyException.class);

        assertThat(goodsMapper.selectGoodsById(GOODS_ID).getStockCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_info", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM miaosha_order", Integer.class)).isEqualTo(1);
    }

    @Test
    void readsOwnOrderWithAllSnapshotFieldsAndPaymentTime() {
        OrderInfo order = newOrder(1L);
        order.setStatus(OrderStatus.PAID.getCode());
        order.setPayTime(CREATED_AT.plusMinutes(1));
        orderMapper.insertOrder(order);

        OrderInfo loaded = orderMapper.selectOrderByIdAndUserId(order.getId(), 1L);

        assertThat(loaded.getId()).isEqualTo(order.getId());
        assertThat(loaded.getUserId()).isEqualTo(1L);
        assertThat(loaded.getGoodsId()).isEqualTo(GOODS_ID);
        assertThat(loaded.getGoodsName()).isEqualTo(order.getGoodsName());
        assertThat(loaded.getGoodsCount()).isEqualTo(1);
        assertThat(loaded.getGoodsPrice()).isEqualByComparingTo("19.90");
        assertThat(loaded.getStatus()).isEqualTo(OrderStatus.PAID.getCode());
        assertThat(loaded.getCreateTime()).isEqualTo(CREATED_AT);
        assertThat(loaded.getPayTime()).isEqualTo(CREATED_AT.plusMinutes(1));
    }

    @Test
    void orderLookupDoesNotExposeOtherUsersOrders() {
        OrderInfo order = newOrder(1L);
        orderMapper.insertOrder(order);

        assertThat(orderMapper.selectOrderByIdAndUserId(order.getId(), 2L)).isNull();
        assertThat(orderMapper.selectOrderByIdAndUserId(999L, 1L)).isNull();
        OrderInfo owned = orderMapper.selectOrderByIdAndUserId(order.getId(), 1L);
        assertThat(owned).isNotNull();
        assertThat(owned.getPayTime()).isNull();
    }

    @Test
    void orderSnapshotAndGoodsImageRemainReadableWithoutSeckillRecord() {
        OrderInfo order = newOrder(1L);
        orderMapper.insertOrder(order);
        jdbc.update("DELETE FROM miaosha_goods WHERE goods_id = ?", GOODS_ID);
        jdbc.update("UPDATE goods SET goods_name = ?, goods_price = ?, goods_img = ? WHERE id = ?",
                "修改后的名称", new BigDecimal("39.99"), "/img/iphonex.png", GOODS_ID);

        OrderInfo loaded = orderMapper.selectOrderByIdAndUserId(order.getId(), 1L);
        Goods goods = goodsMapper.selectGoodsBaseById(loaded.getGoodsId());

        assertThat(loaded.getGoodsName()).isEqualTo(order.getGoodsName());
        assertThat(loaded.getGoodsPrice()).isEqualByComparingTo("19.90");
        assertThat(goods.getId()).isEqualTo(GOODS_ID);
        assertThat(goods.getGoodsName()).isEqualTo("修改后的名称");
        assertThat(goods.getGoodsPrice()).isEqualByComparingTo("39.99");
        assertThat(goods.getGoodsImg()).isEqualTo("/img/iphonex.png");
        assertThat(goods.getGoodsTitle()).isEqualTo("商品标题");
        assertThat(goods.getGoodsDetail()).isEqualTo("商品详情");
        assertThat(goods.getGoodsStock()).isEqualTo(100);
        assertThat(goodsMapper.selectGoodsBaseById(999L)).isNull();
    }

    private OrderInfo newOrder(Long userId) {
        OrderInfo order = new OrderInfo();
        order.setUserId(userId);
        order.setGoodsId(GOODS_ID);
        order.setGoodsName("下单时的商品名称");
        order.setGoodsCount(1);
        order.setGoodsPrice(new BigDecimal("19.90"));
        order.setStatus(OrderStatus.UNPAID.getCode());
        order.setCreateTime(CREATED_AT);
        return order;
    }

    private MiaoshaOrder newPurchase(Long userId, Long goodsId, Long orderId) {
        MiaoshaOrder purchase = new MiaoshaOrder();
        purchase.setUserId(userId);
        purchase.setGoodsId(goodsId);
        purchase.setOrderId(orderId);
        return purchase;
    }
}
