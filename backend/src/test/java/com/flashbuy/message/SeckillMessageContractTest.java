package com.flashbuy.message;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashbuy.common.OutboxStatus;
import com.flashbuy.common.SeckillRequestStatus;
import com.flashbuy.vo.SeckillResultVo;
import com.flashbuy.vo.SeckillSubmitVo;
import org.junit.jupiter.api.Test;

import javax.validation.Validation;
import javax.validation.ValidatorFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeckillMessageContractTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void messageRoundTripKeepsFullLongIdsAndRejectsInvalidEnvelope() throws Exception {
        SeckillOrderMessage message = new SeckillOrderMessage();
        message.setMessageId("00000000000000000000000000000001");
        message.setRequestId("00000000000000000000000000000002");
        message.setUserId(Long.MAX_VALUE);
        message.setGoodsId(3000000000L);
        SeckillOrderMessage decoded = json.readValue(json.writeValueAsString(message), SeckillOrderMessage.class);
        assertThat(decoded.getMessageId()).isEqualTo(message.getMessageId());
        assertThat(decoded.getRequestId()).isEqualTo(message.getRequestId());
        assertThat(decoded.getUserId()).isEqualTo(Long.MAX_VALUE);
        assertThat(decoded.getGoodsId()).isEqualTo(3000000000L);
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(decoded)).isEmpty();
            decoded.setMessageId("INVALID");
            decoded.setRequestId(" ");
            decoded.setUserId(0L);
            decoded.setGoodsId(null);
            assertThat(factory.getValidator().validate(decoded))
                    .extracting(violation -> violation.getPropertyPath().toString())
                    .contains("messageId", "requestId", "userId", "goodsId");
        }
    }

    @Test
    void publicViewsUseNamedBusinessStateWithoutInternalErrors() {
        SeckillSubmitVo submit = new SeckillSubmitVo();
        submit.setRequestId("00000000000000000000000000000001");
        submit.setStatus(SeckillRequestStatus.PROCESSING);
        assertThat(json.valueToTree(submit).get("status").asText()).isEqualTo("PROCESSING");
        SeckillResultVo result = new SeckillResultVo();
        result.setRequestId(submit.getRequestId());
        result.setStatus(SeckillRequestStatus.SUCCESS);
        result.setOrderId(3000000000L);
        JsonNode view = json.valueToTree(result);
        assertThat(view.get("status").asText()).isEqualTo("SUCCESS");
        assertThat(view.get("orderId").asLong()).isEqualTo(3000000000L);
        assertThat(view.has("lastError")).isFalse();
        assertThat(view.has("payload")).isFalse();
        assertThat(view.has("userId")).isFalse();
    }

    @Test
    void persistedStateCodesRoundTripAndUnknownCodesFail() {
        for (SeckillRequestStatus status : SeckillRequestStatus.values()) {
            assertThat(SeckillRequestStatus.fromCode(status.getCode())).isSameAs(status);
        }
        for (OutboxStatus status : OutboxStatus.values()) {
            assertThat(OutboxStatus.fromCode(status.getCode())).isSameAs(status);
        }
        assertThatThrownBy(() -> SeckillRequestStatus.fromCode(99)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OutboxStatus.fromCode(-1)).isInstanceOf(IllegalArgumentException.class);
    }
}
