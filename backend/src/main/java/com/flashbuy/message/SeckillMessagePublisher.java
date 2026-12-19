package com.flashbuy.message;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashbuy.config.RabbitMqConfig;
import com.flashbuy.config.SeckillMqProperties;
import com.flashbuy.config.SeckillPublisherTimeouts;
import com.flashbuy.entity.SeckillMessageOutbox;
import com.flashbuy.entity.SeckillRequest;
import com.flashbuy.service.SeckillOutboxStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 只发送已持久化的固定消息，不创建订单、不修改 Redis 库存。 */
@Slf4j
@Component
@ConditionalOnProperty(name = "flashbuy.mq.enabled", havingValue = "true", matchIfMissing = true)
public class SeckillMessagePublisher {
    private final RabbitTemplate template;
    private final SeckillOutboxStore store;
    private final ObjectMapper json;
    private final Validator validator;
    private final SeckillPublisherTimeouts timeouts;
    private final SeckillMqProperties properties;

    public SeckillMessagePublisher(@Qualifier("seckillRabbitTemplate") RabbitTemplate template,
                                   SeckillOutboxStore store, ObjectMapper json, Validator validator,
                                   SeckillPublisherTimeouts timeouts,
                                   SeckillMqProperties properties) {
        this.template = template;
        this.store = store;
        this.json = json;
        this.validator = validator;
        this.timeouts = timeouts;
        this.properties = properties;
    }

    public void publish(String messageId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("必须在请求和消息事务提交后发送 MQ");
        }
        SeckillMessageOutbox message = store.claim(messageId);
        if (message == null) {
            return;
        }
        if (message.getAttempts() > properties.getMaxAttempts()) {
            store.reviewRequired(message, "发送租约多次过期，已达到自动发送上限");
            return;
        }
        try {
            validate(message);
        } catch (JsonProcessingException | IllegalArgumentException invalid) {
            store.reviewRequired(message, "消息快照或请求归属校验失败");
            return;
        } catch (RuntimeException lookupFailure) {
            log.warn("请求归属核对失败，messageId={}", messageId, lookupFailure);
            store.failed(message, "请求核对失败：" + lookupFailure.getClass().getSimpleName());
            return;
        }

        MessageProperties headers = new MessageProperties();
        headers.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        headers.setContentEncoding(StandardCharsets.UTF_8.name());
        headers.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        headers.setMessageId(message.getMessageId());
        headers.setCorrelationId(message.getRequestId());
        headers.setHeader("x-publish-attempt", message.getAttempts());
        // payload 已是 JSON，直接发送 UTF-8 字节，避免 convertAndSend(String) 再包一层引号。
        Message wireMessage = new Message(message.getPayload().getBytes(StandardCharsets.UTF_8), headers);
        CorrelationData correlation = new CorrelationData(message.getMessageId() + ":" + message.getAttempts());
        Attempt attempt = new Attempt(message);
        try {
            attempt.timeout = timeouts.schedule(() -> attempt.failure("等待 MQ 发送确认超时"),
                    properties.getConfirmTimeoutMs(), TimeUnit.MILLISECONDS);
            correlation.getFuture().addCallback(confirm -> {
                ReturnedMessage returned = correlation.getReturned();
                if (returned != null) {
                    attempt.failure("消息被退回：" + returned.getReplyCode() + " " + returned.getReplyText());
                } else if (confirm != null && confirm.isAck()) {
                    attempt.success();
                } else {
                    attempt.failure("MQ NACK：" + (confirm == null ? "无确认结果" : confirm.getReason()));
                }
            }, failure -> attempt.failure("发送确认异常：" + failure.getClass().getSimpleName()));
            if (!attempt.finished.get()) {
                template.send(RabbitMqConfig.ORDER_EXCHANGE, RabbitMqConfig.ORDER_ROUTING_KEY,
                        wireMessage, correlation);
            }
        } catch (RuntimeException sendFailure) {
            attempt.failure("发送调用异常：" + sendFailure.getClass().getSimpleName());
            log.warn("MQ发送调用失败，messageId={}, attempt={}", messageId, message.getAttempts(), sendFailure);
        }
    }

    private void validate(SeckillMessageOutbox message) throws JsonProcessingException {
        SeckillOrderMessage body = json.readerFor(SeckillOrderMessage.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(message.getPayload());
        if (body == null || !validator.validate(body).isEmpty()
                || !message.getMessageId().equals(body.getMessageId())
                || !message.getRequestId().equals(body.getRequestId())) {
            throw new IllegalArgumentException("消息标识不匹配");
        }
        SeckillRequest request = store.findRequest(body.getRequestId(), body.getUserId());
        if (request == null || !request.getGoodsId().equals(body.getGoodsId())) {
            throw new IllegalArgumentException("请求归属不匹配");
        }
    }

    private final class Attempt {
        private final SeckillMessageOutbox message;
        private final AtomicBoolean finished = new AtomicBoolean();
        private volatile ScheduledFuture<?> timeout;

        private Attempt(SeckillMessageOutbox message) {
            this.message = message;
        }

        private void success() {
            finish(() -> store.confirmed(message));
        }

        private void failure(String reason) {
            finish(() -> store.failed(message, reason));
        }

        private void finish(Runnable update) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            if (timeout != null) {
                timeout.cancel(false);
            }
            try {
                update.run();
            } catch (RuntimeException persistenceFailure) {
                // MQ 结果不能反向回滚；保留 SENDING，后续租约到期后用同一消息幂等重发。
                log.error("MQ发送结果未能落库，等待租约恢复，messageId={}, attempt={}",
                        message.getMessageId(), message.getAttempts(), persistenceFailure);
            }
        }
    }
}
