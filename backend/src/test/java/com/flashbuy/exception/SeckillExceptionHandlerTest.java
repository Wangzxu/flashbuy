package com.flashbuy.exception;

import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.controller.MiaoshaController;
import com.flashbuy.service.SeckillOrderService;
import com.flashbuy.vo.SeckillOrderVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SeckillExceptionHandlerTest {

    private MockMvc mvc;
    private SeckillOrderService service;

    @BeforeEach
    void setUp() {
        service = mock(SeckillOrderService.class);
        MiaoshaController controller = new MiaoshaController();
        ReflectionTestUtils.setField(controller, "seckillOrderServiceq", service);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new SeckillExceptionHandler())
                .build();
    }

    @ParameterizedTest
    @EnumSource(value = ResultStatusOrder.class, names = {
            "SECKILL_GOODS_NOT_FOUND", "SECKILL_NOT_STARTED", "SECKILL_ENDED",
            "STOCK_NOT_ENOUGH", "REPEAT_SECKILL", "MIAOSHA_FAIL"
    })
    void businessFailureReturnsItsOwnCodeAndMessage(ResultStatusOrder error) throws Exception {
        when(service.createOrder(1L, 1L)).thenThrow(new SeckillException(error,
                new IllegalStateException("internal failure details")));
        mvc.perform(post("/miaosha/do_miaosha").requestAttr("loginUserId", 1L)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"goodsId\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(error.getCode()))
                .andExpect(jsonPath("$.message").value(error.getMessage()))
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(jsonPath("$.cause").doesNotExist())
                .andExpect(jsonPath("$.stackTrace").doesNotExist());
    }

    @ParameterizedTest
    @EnumSource(value = ResultStatusOrder.class, names = {"SERVICE_UNAVAILABLE", "SYSTEM_ERROR"})
    void infrastructureFailureReturnsAppropriateServerStatus(ResultStatusOrder error) throws Exception {
        when(service.createOrder(1L, 1L)).thenThrow(new SeckillException(error,
                new IllegalStateException("internal infrastructure details")));

        mvc.perform(post("/miaosha/do_miaosha").requestAttr("loginUserId", 1L)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"goodsId\":1}"))
                .andExpect(status().is(error == ResultStatusOrder.SERVICE_UNAVAILABLE ? 503 : 500))
                .andExpect(jsonPath("$.code").value(error.getCode()))
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(jsonPath("$.cause").doesNotExist())
                .andExpect(jsonPath("$.stackTrace").doesNotExist());
    }

    @Test
    void exceptionIsRuntimeExceptionAndPreservesCause() {
        RuntimeException cause = new RuntimeException("internal database failure");
        SeckillException exception = new SeckillException(ResultStatusOrder.REPEAT_SECKILL, cause);

        assertThat(exception).isInstanceOf(RuntimeException.class);
        assertThat(exception.getStatus()).isSameAs(ResultStatusOrder.REPEAT_SECKILL);
        assertThat(exception.getMessage()).isEqualTo(ResultStatusOrder.REPEAT_SECKILL.getMessage());
        assertThat(exception.getCause()).isSameAs(cause);
    }

    @Test
    void missingStatusIsRejected() {
        assertThatThrownBy(() -> new SeckillException(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void databaseFailureReturnsServerErrorWithoutInternalDetails() throws Exception {
        when(service.createOrder(1L, 1L)).thenThrow(
                new DataAccessResourceFailureException("internal connection details"));

        mvc.perform(post("/miaosha/do_miaosha").requestAttr("loginUserId", 1L)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"goodsId\":1}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(ResultStatusOrder.SYSTEM_DB_ERROR.getCode()))
                .andExpect(jsonPath("$.message").value(ResultStatusOrder.SYSTEM_DB_ERROR.getMessage()))
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(jsonPath("$.cause").doesNotExist())
                .andExpect(jsonPath("$.stackTrace").doesNotExist());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"goodsId\":0}", "{\"goodsId\":-1}", "{", ""})
    void invalidJsonOrGoodsIdDoesNotCallService(String body) throws Exception {
        mvc.perform(post("/miaosha/do_miaosha").requestAttr("loginUserId", 1L)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ResultStatusOrder.PARAM_ERROR.getCode()));
        verifyNoInteractions(service);
    }

    @Test
    void validRequestUsesAuthenticatedUserIdAndReturnsOrderId() throws Exception {
        SeckillOrderVo order = new SeckillOrderVo();
        order.setOrderId(101L);
        when(service.createOrder(1L, 1L)).thenReturn(order);

        mvc.perform(post("/miaosha/do_miaosha").requestAttr("loginUserId", 1L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"goodsId\":1,\"userId\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.orderId").value(101));
        verify(service).createOrder(1L, 1L);
    }
}
