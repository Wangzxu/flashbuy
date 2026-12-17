package com.flashbuy.controller;

import com.flashbuy.common.LoginConstants;
import com.flashbuy.common.OrderStatus;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.common.SeckillReserveStatus;
import com.flashbuy.common.SeckillStockMutationStatus;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.mapper.OrderMapper;
import com.flashbuy.service.LoginTokenService;
import com.flashbuy.service.SeckillStockService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.http.MediaType;

import javax.servlet.http.Cookie;
import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 实际执行 Controller、Service、MyBatis、H2 和登录拦截器，模拟token映射和Redis库存组件。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:order-detail;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class OrderControllerTest {

    private static final Long GOODS_ID = 3000000000L;
    private static final String OWNER_TOKEN = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String OTHER_TOKEN = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 14, 10, 30);

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;
    @SpyBean private OrderMapper orderMapper;
    @MockBean private LoginTokenService tokenService;
    @MockBean private SeckillStockService stockService;
    private Long orderId;

    @BeforeEach
    void setUp() {
        reset(orderMapper);
        when(stockService.reserve(anyLong(), anyLong(), anyString())).thenReturn(SeckillReserveStatus.SUCCESS);
        when(stockService.confirm(anyLong(), anyLong(), anyString(), anyLong()))
                .thenReturn(SeckillStockMutationStatus.SUCCESS);
        when(stockService.restoreCancelledOrderStock(anyLong(), anyLong(), anyLong(), anyInt()))
                .thenReturn(SeckillStockMutationStatus.SUCCESS);
        when(tokenService.getUserId(any())).thenReturn(null);
        when(tokenService.getUserId(OWNER_TOKEN)).thenReturn(1L);
        when(tokenService.getUserId(OTHER_TOKEN)).thenReturn(2L);

        OrderInfo order = new OrderInfo();
        order.setUserId(1L);
        order.setGoodsId(GOODS_ID);
        order.setGoodsName("下单时的商品名称");
        order.setGoodsCount(1);
        order.setGoodsPrice(new BigDecimal("19.90"));
        order.setStatus(OrderStatus.UNPAID.getCode());
        order.setCreateTime(CREATED_AT);
        orderMapper.insertOrder(order);
        orderId = order.getId();
    }

    @Test
    void ownerCanReadSnapshotAndGoodsImage() throws Exception {
        mvc.perform(get("/order/detail/{id}", orderId).cookie(cookie(OWNER_TOKEN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.orderId").value(orderId))
                .andExpect(jsonPath("$.data.goodsId").value(GOODS_ID))
                .andExpect(jsonPath("$.data.goodsName").value("下单时的商品名称"))
                .andExpect(jsonPath("$.data.goodsPrice").value(19.90))
                .andExpect(jsonPath("$.data.goodsCount").value(1))
                .andExpect(jsonPath("$.data.goodsImg").value("/img/mi6.png"))
                .andExpect(jsonPath("$.data.status").value(0))
                .andExpect(jsonPath("$.data.createTime").value(startsWith("2026-12-14T10:30")))
                .andExpect(jsonPath("$.data.payTime").isEmpty())
                .andExpect(jsonPath("$.data.userId").doesNotExist());
    }

    @Test
    void anotherUsersOrderAndMissingOrderBothReturnNotFound() throws Exception {
        mvc.perform(get("/order/detail/{id}", orderId).cookie(cookie(OTHER_TOKEN)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ResultStatusOrder.ORDER_NOT_EXIST.getCode()))
                .andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get("/order/detail/999").cookie(cookie(OWNER_TOKEN)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ResultStatusOrder.ORDER_NOT_EXIST.getCode()))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void requestWithoutCookieIsRejectedBeforeOrderQuery() throws Exception {
        mvc.perform(get("/order/detail/{id}", orderId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(ResultStatusOrder.LOGIN_EXPIRED.getCode()));
        verify(orderMapper, never()).selectOrderByIdAndUserId(any(), any());
    }

    @Test
    void unknownTokenIsRejectedBeforeOrderQuery() throws Exception {
        mvc.perform(get("/order/detail/{id}", orderId)
                        .cookie(cookie("cccccccccccccccccccccccccccccccc")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(ResultStatusOrder.LOGIN_EXPIRED.getCode()));
        verify(orderMapper, never()).selectOrderByIdAndUserId(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "abc", "9223372036854775808"})
    void invalidOrderIdReturnsParameterError(String id) throws Exception {
        mvc.perform(get("/order/detail/{id}", id).cookie(cookie(OWNER_TOKEN)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ResultStatusOrder.PARAM_ERROR.getCode()));
        verify(orderMapper, never()).selectOrderByIdAndUserId(any(), any());
    }

    @Test
    void databaseFailureReturnsServerErrorWithoutInternalDetails() throws Exception {
        doThrow(new DataAccessResourceFailureException("internal database failure"))
                .when(orderMapper).selectOrderByIdAndUserId(orderId, 1L);

        mvc.perform(get("/order/detail/{id}", orderId).cookie(cookie(OWNER_TOKEN)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(ResultStatusOrder.SYSTEM_DB_ERROR.getCode()))
                .andExpect(jsonPath("$.message").value(ResultStatusOrder.SYSTEM_DB_ERROR.getMessage()))
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(jsonPath("$.stackTrace").doesNotExist());
    }

    @Test
    void snapshotSurvivesProductChangesAndRemovedSeckillActivity() throws Exception {
        jdbc.update("DELETE FROM miaosha_goods WHERE goods_id = ?", GOODS_ID);
        jdbc.update("UPDATE goods SET goods_name = ?, goods_price = ?, goods_img = ? WHERE id = ?",
                "商品新名称", new BigDecimal("39.99"), "/img/iphonex.png", GOODS_ID);

        mvc.perform(get("/order/detail/{id}", orderId).cookie(cookie(OWNER_TOKEN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.goodsName").value("下单时的商品名称"))
                .andExpect(jsonPath("$.data.goodsPrice").value(19.90))
                .andExpect(jsonPath("$.data.goodsImg").value("/img/iphonex.png"));
    }

    @Test
    void paidOrderIncludesStoredStatusAndPaymentTime() throws Exception {
        jdbc.update("UPDATE order_info SET status = ?, pay_time = ? WHERE id = ?",
                OrderStatus.PAID.getCode(), CREATED_AT.plusMinutes(1), orderId);

        mvc.perform(get("/order/detail/{id}", orderId).cookie(cookie(OWNER_TOKEN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(1))
                .andExpect(jsonPath("$.data.payTime").value(startsWith("2026-12-14T10:31")));
    }

    @Test
    void newlyCreatedSeckillOrderCanBeReadByItsOwner() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("UPDATE miaosha_goods SET start_date = ?, end_date = ? WHERE goods_id = ?",
                now.minusHours(1), now.plusHours(1), GOODS_ID);

        MvcResult placed = mvc.perform(post("/miaosha/do_miaosha").cookie(cookie(OWNER_TOKEN))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"goodsId\":" + GOODS_ID + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        long placedOrderId = objectMapper.readTree(placed.getResponse().getContentAsByteArray())
                .path("data").path("orderId").asLong();

        ArgumentCaptor<String> requestId = ArgumentCaptor.forClass(String.class);
        verify(stockService).reserve(eq(1L), eq(GOODS_ID), requestId.capture());
        verify(stockService).confirm(1L, GOODS_ID, requestId.getValue(), placedOrderId);
        org.assertj.core.api.Assertions.assertThat(orderMapper.selectOrderByRequestId(requestId.getValue()).getId())
                .isEqualTo(placedOrderId);

        mvc.perform(get("/order/detail/{id}", placedOrderId).cookie(cookie(OWNER_TOKEN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderId").value(placedOrderId))
                .andExpect(jsonPath("$.data.goodsId").value(GOODS_ID))
                .andExpect(jsonPath("$.data.goodsName").value("测试商品"))
                .andExpect(jsonPath("$.data.goodsPrice").value(19.90))
                .andExpect(jsonPath("$.data.status").value(0));
    }

    private Cookie cookie(String token) {
        return new Cookie(LoginConstants.COOKIE_NAME, token);
    }

    @Test
    void cancelIsIdempotentAndStoresCompletedStockTask() throws Exception {
        for (int retry = 0; retry < 2; retry++) {
            mvc.perform(post("/order/cancel/{id}", orderId).cookie(cookie(OWNER_TOKEN)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        }
        org.assertj.core.api.Assertions.assertThat(orderMapper.selectOrderByIdAndUserId(orderId, 1L).getStatus())
                .isEqualTo(OrderStatus.CLOSED.getCode());
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                "SELECT stock_count FROM miaosha_goods WHERE goods_id = ?", Integer.class, GOODS_ID)).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                "SELECT status FROM order_cancel_stock_task WHERE order_id = ?", Integer.class, orderId)).isEqualTo(1);
        verify(stockService, times(1)).restoreCancelledOrderStock(1L, GOODS_ID, orderId, 1);
    }

    @Test
    void cancelRejectsOtherUserAndPaidOrderBeforeStockSynchronization() throws Exception {
        mvc.perform(post("/order/cancel/{id}", orderId).cookie(cookie(OTHER_TOKEN)))
                .andExpect(status().isNotFound());
        jdbc.update("UPDATE order_info SET status = 1 WHERE id = ?", orderId);
        mvc.perform(post("/order/cancel/{id}", orderId).cookie(cookie(OWNER_TOKEN)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ResultStatusOrder.ORDER_CANNOT_CANCEL.getCode()));
        verify(stockService, never()).restoreCancelledOrderStock(anyLong(), anyLong(), anyLong(), anyInt());
    }
}
