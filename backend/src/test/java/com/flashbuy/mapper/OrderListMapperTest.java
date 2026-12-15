package com.flashbuy.mapper;

import com.flashbuy.entity.OrderInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 真实 MyBatis XML 与隔离 H2，验证归属过滤、分页边界和稳定排序。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:seckill-mapper;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class OrderListMapperTest {

    private static final Long GOODS_ID = 3000000000L;
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 15, 10, 0);

    @Autowired private OrderMapper orderMapper;
    @Autowired private JdbcTemplate jdbc;
    private final List<Long> ownerOrderIds = new ArrayList<>();
    private Long otherOrderId;

    @BeforeEach
    void seedOrders() {
        ownerOrderIds.clear();
        ownerOrderIds.add(insertOrder(1L, "订单一", 0, CREATED_AT));
        ownerOrderIds.add(insertOrder(1L, "订单二", 1, CREATED_AT.plusMinutes(1)));
        ownerOrderIds.add(insertOrder(1L, "订单三", 2, CREATED_AT.plusMinutes(2)));
        ownerOrderIds.add(insertOrder(1L, "订单四", 0, CREATED_AT.plusMinutes(2)));
        otherOrderId = insertOrder(2L, "他人的订单", 0, CREATED_AT.plusMinutes(3));
    }

    @Test
    void paginatesAllStatusesWithStableOrderForEqualCreationTimes() {
        assertThat(orderMapper.countOrdersByUserId(1L)).isEqualTo(4);
        assertThat(orderMapper.selectOrderPage(1L, 0L, 2)).extracting(OrderInfo::getId)
                .containsExactly(ownerOrderIds.get(3), ownerOrderIds.get(2));
        assertThat(orderMapper.selectOrderPage(1L, 2L, 2)).extracting(OrderInfo::getId)
                .containsExactly(ownerOrderIds.get(1), ownerOrderIds.get(0));
    }

    @Test
    void countAndPageBothRestrictResultsToCurrentUser() {
        assertThat(orderMapper.countOrdersByUserId(2L)).isEqualTo(1);
        assertThat(orderMapper.selectOrderPage(2L, 0L, 50)).extracting(OrderInfo::getId)
                .containsExactly(otherOrderId);
        assertThat(orderMapper.selectOrderPage(1L, 0L, 50)).extracting(OrderInfo::getUserId)
                .containsOnly(1L).hasSize(4);
    }

    @Test
    void missingUserAndOutOfRangePageReturnEmptyLists() {
        assertThat(orderMapper.countOrdersByUserId(999L)).isZero();
        assertThat(orderMapper.selectOrderPage(999L, 0L, 10)).isEmpty();
        assertThat(orderMapper.selectOrderPage(1L, 4L, 2)).isEmpty();
        assertThat(orderMapper.countOrdersByUserId(1L)).isEqualTo(4);
    }

    @Test
    void listKeepsOrderSnapshotAfterProductChangeAndRemovedActivity() {
        jdbc.update("DELETE FROM miaosha_goods WHERE goods_id = ?", GOODS_ID);
        jdbc.update("UPDATE goods SET goods_name = ?, goods_price = ? WHERE id = ?",
                "商品新名称", new BigDecimal("39.99"), GOODS_ID);

        List<OrderInfo> page = orderMapper.selectOrderPage(1L, 0L, 10);

        assertThat(page).hasSize(4);
        assertThat(page).extracting(OrderInfo::getGoodsName)
                .containsExactly("订单四", "订单三", "订单二", "订单一");
        assertThat(page).extracting(OrderInfo::getGoodsPrice)
                .allSatisfy(price -> assertThat(price).isEqualByComparingTo("19.90"));
    }

    private Long insertOrder(Long userId, String name, int status, LocalDateTime createTime) {
        OrderInfo order = new OrderInfo();
        order.setUserId(userId);
        order.setGoodsId(GOODS_ID);
        order.setGoodsName(name);
        order.setGoodsCount(1);
        order.setGoodsPrice(new BigDecimal("19.90"));
        order.setStatus(status);
        order.setCreateTime(createTime);
        orderMapper.insertOrder(order);
        return order.getId();
    }
}
