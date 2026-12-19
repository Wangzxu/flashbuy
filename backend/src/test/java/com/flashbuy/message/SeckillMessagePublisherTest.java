package com.flashbuy.message;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashbuy.config.RabbitMqConfig;
import com.flashbuy.config.SeckillMessagePublishJob;
import com.flashbuy.config.SeckillMqProperties;
import com.flashbuy.config.SeckillPublisherTimeouts;
import com.flashbuy.entity.SeckillMessageOutbox;
import com.flashbuy.entity.SeckillRequest;
import com.flashbuy.mapper.SeckillMessageOutboxMapper;
import com.flashbuy.service.SeckillOutboxStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.validation.Validation;
import javax.validation.ValidatorFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SeckillMessagePublisherTest {
    private static final String MESSAGE_ID = "00000000000000000000000000000011";
    private static final String REQUEST_ID = "00000000000000000000000000000001";
    private static ValidatorFactory validation;
    private RabbitTemplate template;
    private SeckillOutboxStore store;
    private SeckillPublisherTimeouts timers;
    private ScheduledFuture<?> timer;
    private SeckillMessageOutbox message;
    private SeckillRequest request;
    private SeckillMqProperties properties;
    private SeckillMessagePublisher publisher;
    private AtomicReference<CorrelationData> correlation;
    private AtomicReference<Runnable> timeout;

    @BeforeAll static void openValidation() { validation = Validation.buildDefaultValidatorFactory(); }
    @AfterAll static void closeValidation() { validation.close(); }

    @BeforeEach
    void setup() {
        template = mock(RabbitTemplate.class);
        store = mock(SeckillOutboxStore.class);
        timers = mock(SeckillPublisherTimeouts.class);
        timer = mock(ScheduledFuture.class);
        properties = new SeckillMqProperties();
        message = new SeckillMessageOutbox();
        message.setMessageId(MESSAGE_ID);
        message.setRequestId(REQUEST_ID);
        message.setAttempts(1);
        message.setPayload("{\"messageId\":\"" + MESSAGE_ID + "\",\"requestId\":\"" + REQUEST_ID
                + "\",\"userId\":1,\"goodsId\":3000000000}");
        request = new SeckillRequest();
        request.setRequestId(REQUEST_ID);
        request.setUserId(1L);
        request.setGoodsId(3000000000L);
        when(store.claim(MESSAGE_ID)).thenReturn(message);
        when(store.findRequest(REQUEST_ID, 1L)).thenReturn(request);
        correlation = new AtomicReference<>();
        timeout = new AtomicReference<>();
        doAnswer(call -> { correlation.set(call.getArgument(3)); return null; })
                .when(template).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        doAnswer(call -> { timeout.set(call.getArgument(0)); return timer; })
                .when(timers).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        publisher = new SeckillMessagePublisher(template, store, new ObjectMapper(),
                validation.getValidator(), timers, properties);
    }

    @Test
    void ackConfirmsRawPersistentJsonWithStableIdentifiers() {
        publisher.publish(MESSAGE_ID);
        ArgumentCaptor<Message> wire = ArgumentCaptor.forClass(Message.class);
        verify(template).send(eq(RabbitMqConfig.ORDER_EXCHANGE), eq(RabbitMqConfig.ORDER_ROUTING_KEY),
                wire.capture(), any(CorrelationData.class));
        assertThat(new String(wire.getValue().getBody(), StandardCharsets.UTF_8)).isEqualTo(message.getPayload());
        MessageProperties headers = wire.getValue().getMessageProperties();
        assertThat(headers.getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(headers.getContentType()).isEqualTo("application/json");
        assertThat(headers.getMessageId()).isEqualTo(MESSAGE_ID);
        assertThat(headers.getCorrelationId()).isEqualTo(REQUEST_ID);
        assertThat(headers.getHeaders().get("x-publish-attempt")).isEqualTo(1);
        assertThat(correlation.get().getId()).isEqualTo(MESSAGE_ID + ":1");
        correlation.get().getFuture().set(new CorrelationData.Confirm(true, null));
        verify(store).confirmed(message);
        verify(store, never()).failed(any(), anyString());
        verify(timer).cancel(false);
    }

    @Test
    void returnedMessageMustNotBecomeConfirmedEvenWhenBrokerAcks() {
        publisher.publish(MESSAGE_ID);
        correlation.get().setReturned(new ReturnedMessage(new Message(new byte[0], new MessageProperties()),
                312, "NO_ROUTE", RabbitMqConfig.ORDER_EXCHANGE, RabbitMqConfig.ORDER_ROUTING_KEY));
        correlation.get().getFuture().set(new CorrelationData.Confirm(true, null));
        verify(store).failed(eq(message), contains("NO_ROUTE"));
        verify(store, never()).confirmed(any());
    }

    @Test
    void nackSchedulesFailure() {
        publisher.publish(MESSAGE_ID);
        correlation.get().getFuture().set(new CorrelationData.Confirm(false, "broker unavailable"));
        verify(store).failed(eq(message), contains("NACK"));
        verify(store, never()).confirmed(any());
    }

    @Test
    void timeoutWinsOnceAndLateAckDoesNotOverwriteIt() {
        publisher.publish(MESSAGE_ID);
        timeout.get().run();
        correlation.get().getFuture().set(new CorrelationData.Confirm(true, null));
        verify(store, times(1)).failed(eq(message), contains("超时"));
        verify(store, never()).confirmed(any());
    }

    @Test
    void ackWinsOnceAndLateTimeoutDoesNotScheduleRetry() {
        publisher.publish(MESSAGE_ID);
        correlation.get().getFuture().set(new CorrelationData.Confirm(true, null));
        timeout.get().run();
        verify(store, times(1)).confirmed(message);
        verify(store, never()).failed(any(), anyString());
    }

    @Test
    void synchronousConnectionFailureIsRetriedWithoutChangingBusinessState() {
        doThrow(new AmqpConnectException(new IOException("unavailable"))).when(template)
                .send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        publisher.publish(MESSAGE_ID);
        verify(store).failed(eq(message), contains("AmqpConnectException"));
        verify(store, never()).confirmed(any());
        verify(store, never()).reviewRequired(any(), anyString());
    }

    @Test
    void failedFutureSchedulesRetry() {
        publisher.publish(MESSAGE_ID);
        correlation.get().getFuture().setException(new IOException("closed"));
        verify(store).failed(eq(message), contains("IOException"));
    }

    @Test
    void malformedOrMismatchedPayloadIsBlockedBeforeNetworkSend() {
        message.setPayload("{broken json}");
        publisher.publish(MESSAGE_ID);
        verify(store).reviewRequired(eq(message), contains("校验失败"));
        verifyNoInteractions(template, timers);
    }

    @Test
    void unknownJsonFieldsAreRejectedInsteadOfSilentlyPublishingThem() {
        message.setPayload(message.getPayload().replace("\"userId\":1", "\"unexpected\":true,\"userId\":1"));
        publisher.publish(MESSAGE_ID);
        verify(store).reviewRequired(eq(message), contains("校验失败"));
        verifyNoInteractions(template, timers);
    }

    @Test
    void messageMustMatchStoredRequestIdAndOwnerAndGoods() {
        message.setPayload(message.getPayload().replace(REQUEST_ID, "00000000000000000000000000000099"));
        publisher.publish(MESSAGE_ID);
        verify(store).reviewRequired(eq(message), contains("校验失败"));
        verifyNoInteractions(template, timers);
    }

    @Test
    void missingOwnedRequestCannotBeSent() {
        when(store.findRequest(REQUEST_ID, 1L)).thenReturn(null);
        publisher.publish(MESSAGE_ID);
        verify(store).reviewRequired(eq(message), contains("校验失败"));
        verifyNoInteractions(template, timers);
    }

    @Test
    void requestLookupDatabaseFailureIsRetryable() {
        when(store.findRequest(REQUEST_ID, 1L)).thenThrow(new DataAccessResourceFailureException("DB unavailable"));
        publisher.publish(MESSAGE_ID);
        verify(store).failed(eq(message), contains("请求核对失败"));
        verifyNoInteractions(template, timers);
    }

    @Test
    void noClaimMeansNoPublishAndTooManyExpiredLeasesRequireReview() {
        when(store.claim(MESSAGE_ID)).thenReturn(null);
        publisher.publish(MESSAGE_ID);
        verifyNoInteractions(template, timers);
        when(store.claim(MESSAGE_ID)).thenReturn(message);
        message.setAttempts(properties.getMaxAttempts() + 1);
        publisher.publish(MESSAGE_ID);
        verify(store).reviewRequired(eq(message), contains("上限"));
        verifyNoInteractions(template, timers);
    }

    @Test
    void resultWriteFailureDoesNotEscapeCallbackOrPretendToHaveRecordedSuccess() {
        doThrow(new DataAccessResourceFailureException("DB unavailable")).when(store).confirmed(message);
        publisher.publish(MESSAGE_ID);
        assertThatCode(() -> correlation.get().getFuture().set(new CorrelationData.Confirm(true, null)))
                .doesNotThrowAnyException();
        verify(store, times(1)).confirmed(message);
        verify(store, never()).failed(any(), anyString());
    }

    @Test
    void activeBusinessTransactionCannotSendBeforeCommit() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> publisher.publish(MESSAGE_ID)).isInstanceOf(IllegalStateException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verify(store, never()).claim(anyString());
        verifyNoInteractions(template, timers);
    }

    @Test
    void batchContinuesAfterOneMessageFails() {
        SeckillMessageOutboxMapper mapper = mock(SeckillMessageOutboxMapper.class);
        SeckillMessagePublisher sender = mock(SeckillMessagePublisher.class);
        when(mapper.selectDueMessageIds(any(), eq(50))).thenReturn(Arrays.asList("first", "second"));
        doThrow(new DataAccessResourceFailureException("DB unavailable")).when(sender).publish("first");
        new SeckillMessagePublishJob(mapper, sender, properties).retryPending();
        verify(sender).publish("first");
        verify(sender).publish("second");
    }

    @Test
    void leaseMustOutliveConfirmationTimeout() {
        properties.setLeaseSeconds(1);
        properties.setConfirmTimeoutMs(1000);
        assertThat(validation.getValidator().validate(properties)).isNotEmpty();
        properties.setLeaseSeconds(2);
        assertThat(validation.getValidator().validate(properties)).isEmpty();
    }
}
