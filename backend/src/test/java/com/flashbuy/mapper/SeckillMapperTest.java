package com.flashbuy.mapper;

import com.flashbuy.common.OrderStatus;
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
