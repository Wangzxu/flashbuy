package com.flashbuy.message;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashbuy.common.OutboxStatus;
import com.flashbuy.common.SeckillRequestStatus;
import com.flashbuy.config.RabbitMqConfig;
import com.flashbuy.config.SeckillMessagePublishJob;
import com.flashbuy.config.SeckillMqProperties;
import com.flashbuy.config.SeckillPublisherTimeouts;
import com.flashbuy.entity.SeckillMessageOutbox;
import com.flashbuy.entity.SeckillRequest;
import com.flashbuy.mapper.SeckillMessageOutboxMapper;
import com.flashbuy.mapper.SeckillRequestMapper;
import com.flashbuy.service.SeckillOutboxStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariables;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.validation.Validator;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 真实 RabbitMQ，仅允许专用测试 vhost；业务数据使用隔离 H2。 */
@EnabledIfEnvironmentVariables({
        @EnabledIfEnvironmentVariable(named = "FLASHBUY_RABBITMQ_TEST_PORT", matches = "\\d+"),
        @EnabledIfEnvironmentVariable(named = "FLASHBUY_RABBITMQ_TEST_VHOST", matches = "flashbuy_mq_test_[a-zA-Z0-9_]+")
})
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:mq-publisher-it;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "flashbuy.mq.enabled=true", "flashbuy.mq.publisher-job-enabled=false",
        "spring.rabbitmq.host=127.0.0.1", "spring.rabbitmq.port=${FLASHBUY_RABBITMQ_TEST_PORT:5672}",
        "spring.rabbitmq.virtual-host=${FLASHBUY_RABBITMQ_TEST_VHOST:unused}",
        "spring.rabbitmq.username=guest", "spring.rabbitmq.password=guest"
})
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class SeckillMessagePublisherRabbitIntegrationTest {
    @Autowired private SeckillMessagePublisher publisher;
    @Autowired private SeckillOutboxStore store;
    @Autowired private SeckillMessageOutboxMapper outbox;
    @Autowired private SeckillRequestMapper requests;
    @Autowired private SeckillMqProperties properties;
    @Autowired private RabbitAdmin admin;
    @Autowired @Qualifier("seckillRabbitTemplate") private RabbitTemplate template;
    @Autowired private SeckillPublisherTimeouts timeouts;
    @Autowired private ObjectMapper json;
    @Autowired private Validator validator;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void emptyIsolatedQueues() {
        assertThat(((CachingConnectionFactory) template.getConnectionFactory()).getVirtualHost())
                .startsWith("flashbuy_mq_test_");
        admin.purgeQueue(RabbitMqConfig.ORDER_QUEUE);
        admin.purgeQueue(RabbitMqConfig.DEAD_QUEUE);
    }

    @Test
    void persistentJsonIsRoutedAndConfirmedWithoutCreatingOrder() throws Exception {
        SeckillMessageOutbox message = insertMessage(1);
        publisher.publish(message.getMessageId());
        awaitStatus(message, OutboxStatus.CONFIRMED);
        Message received = template.receive(RabbitMqConfig.ORDER_QUEUE, 3000);
        assertWireMessage(message, received);
        assertThat(requests.selectByRequestIdAndUserId(message.getRequestId(), 1L).getStatus())
                .isEqualTo(SeckillRequestStatus.PROCESSING.getCode());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_info", Integer.class)).isZero();
    }

    @Test
    void returnAndAckIsRetriedAfterBindingIsRestored() throws Exception {
        SeckillMessageOutbox message = insertMessage(2);
        Binding binding = orderBinding();
        admin.removeBinding(binding);
        try {
            publisher.publish(message.getMessageId());
            awaitStatus(message, OutboxStatus.PENDING);
            SeckillMessageOutbox failed = outbox.selectByMessageId(message.getMessageId());
            assertThat(failed.getAttempts()).isEqualTo(1);
            assertThat(failed.getLastError()).contains("312", "NO_ROUTE");
            assertThat(failed.getNextAttemptAt()).isAfter(now());
            assertThat(template.receive(RabbitMqConfig.ORDER_QUEUE, 100)).isNull();
        } finally {
            admin.declareBinding(binding);
        }
        makeDue(message);
        retryJob().retryPending();
        awaitStatus(message, OutboxStatus.CONFIRMED);
        assertThat(outbox.selectByMessageId(message.getMessageId()).getAttempts()).isEqualTo(2);
        assertWireMessage(message, template.receive(RabbitMqConfig.ORDER_QUEUE, 3000));
    }

    @Test
    void realConnectionFailureRetainsTaskForLaterSuccessfulRetry() throws Exception {
        SeckillMessageOutbox message = insertMessage(3);
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) { unusedPort = socket.getLocalPort(); }
        CachingConnectionFactory unavailable = new CachingConnectionFactory("127.0.0.1", unusedPort);
        unavailable.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        unavailable.setPublisherReturns(true);
        unavailable.setConnectionTimeout(500);
        RabbitTemplate offlineTemplate = new RabbitTemplate(unavailable);
        offlineTemplate.setMandatory(true);
        try {
            new SeckillMessagePublisher(offlineTemplate, store, json, validator, timeouts, properties)
                    .publish(message.getMessageId());
            awaitStatus(message, OutboxStatus.PENDING);
        } finally { unavailable.destroy(); }
        assertThat(outbox.selectByMessageId(message.getMessageId()).getLastError()).contains("发送调用异常");
        makeDue(message);
        retryJob().retryPending();
        awaitStatus(message, OutboxStatus.CONFIRMED);
        assertWireMessage(message, template.receive(RabbitMqConfig.ORDER_QUEUE, 3000));
    }

    @Test
    void concurrentPublishersSendOneMessageForOneClaim() throws Exception {
        SeckillMessageOutbox message = insertMessage(4);
        ExecutorService executor = Executors.newFixedThreadPool(12);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> calls = new ArrayList<>();
        try {
            for (int i = 0; i < 12; i++) {
                calls.add(executor.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) { throw new IllegalStateException("启动超时"); }
                    publisher.publish(message.getMessageId());
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> call : calls) { call.get(10, TimeUnit.SECONDS); }
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        awaitStatus(message, OutboxStatus.CONFIRMED);
        assertThat(outbox.selectByMessageId(message.getMessageId()).getAttempts()).isEqualTo(1);
        assertWireMessage(message, template.receive(RabbitMqConfig.ORDER_QUEUE, 3000));
        assertThat(template.receive(RabbitMqConfig.ORDER_QUEUE, 100)).isNull();
    }

    @Test
    void expiredSendingLeaseRecoversAfterSenderDisappears() throws Exception {
        SeckillMessageOutbox message = insertMessage(5);
        assertThat(outbox.claimForSend(message.getMessageId(), 0, now().minusMinutes(1), now().minusSeconds(30)))
                .isEqualTo(1);
        retryJob().retryPending();
        awaitStatus(message, OutboxStatus.CONFIRMED);
        assertThat(outbox.selectByMessageId(message.getMessageId()).getAttempts()).isEqualTo(2);
        assertWireMessage(message, template.receive(RabbitMqConfig.ORDER_QUEUE, 3000));
    }

    @Test
    void invalidSnapshotIsBlockedWithoutSendingOrFailingPurchase() throws Exception {
        SeckillMessageOutbox message = insertMessage(6);
        jdbc.update("UPDATE seckill_message_outbox SET payload = ? WHERE message_id = ?", "{invalid}", message.getMessageId());
        publisher.publish(message.getMessageId());
        awaitStatus(message, OutboxStatus.REVIEW_REQUIRED);
        assertThat(template.receive(RabbitMqConfig.ORDER_QUEUE, 100)).isNull();
        assertThat(requests.selectByRequestIdAndUserId(message.getRequestId(), 1L).getStatus())
                .isEqualTo(SeckillRequestStatus.PROCESSING.getCode());
    }

    @Test
    void retryLimitStopsSendingForReviewWithoutReleasingPurchase() throws Exception {
        SeckillMessageOutbox message = insertMessage(9);
        jdbc.update("UPDATE seckill_message_outbox SET attempts = ? WHERE message_id = ?",
                properties.getMaxAttempts() - 1, message.getMessageId());
        Binding binding = orderBinding();
        admin.removeBinding(binding);
        try {
            publisher.publish(message.getMessageId());
            awaitStatus(message, OutboxStatus.REVIEW_REQUIRED);
            retryJob().retryPending();
            SeckillMessageOutbox stopped = outbox.selectByMessageId(message.getMessageId());
            assertThat(stopped.getAttempts()).isEqualTo(properties.getMaxAttempts());
            assertThat(stopped.getLastError()).contains("上限", "NO_ROUTE");
            assertThat(template.receive(RabbitMqConfig.ORDER_QUEUE, 100)).isNull();
            assertThat(requests.selectByRequestIdAndUserId(message.getRequestId(), 1L).getStatus())
                    .isEqualTo(SeckillRequestStatus.PROCESSING.getCode());
        } finally { admin.declareBinding(binding); }
    }

    @Test
    void deadLetterTopologyRoutesRejectedMessage() throws Exception {
        SeckillMessageOutbox message = insertMessage(7);
        publisher.publish(message.getMessageId());
        awaitStatus(message, OutboxStatus.CONFIRMED);
        template.execute(channel -> {
            com.rabbitmq.client.GetResponse received = channel.basicGet(RabbitMqConfig.ORDER_QUEUE, false);
            assertThat(received).isNotNull();
            channel.basicReject(received.getEnvelope().getDeliveryTag(), false);
            return null;
        });
        assertWireMessage(message, template.receive(RabbitMqConfig.DEAD_QUEUE, 3000));
    }

    @Test
    void ackWriteFailureLeavesLeaseAndRecoveryMayRedeliverSameIdentifiers() throws Exception {
        SeckillMessageOutbox message = insertMessage(8);
        SeckillOutboxStore faulty = mock(SeckillOutboxStore.class, delegatesTo(store));
        CountDownLatch failedWrite = new CountDownLatch(1);
        doAnswer(call -> {
            failedWrite.countDown();
            throw new DataAccessResourceFailureException("模拟确认写库失败");
        }).when(faulty).confirmed(any());
        new SeckillMessagePublisher(template, faulty, json, validator, timeouts, properties).publish(message.getMessageId());
        assertThat(failedWrite.await(8, TimeUnit.SECONDS)).isTrue();
        assertThat(outbox.selectByMessageId(message.getMessageId()).getStatus()).isEqualTo(OutboxStatus.SENDING.getCode());
        makeDue(message);
        retryJob().retryPending();
        awaitStatus(message, OutboxStatus.CONFIRMED);
        assertThat(outbox.selectByMessageId(message.getMessageId()).getAttempts()).isEqualTo(2);
        assertWireMessage(message, template.receive(RabbitMqConfig.ORDER_QUEUE, 3000));
        assertWireMessage(message, template.receive(RabbitMqConfig.ORDER_QUEUE, 3000));
        assertThat(template.receive(RabbitMqConfig.ORDER_QUEUE, 100)).isNull();
    }

    private SeckillMessageOutbox insertMessage(int number) throws Exception {
        String requestId = String.format("%032x", number);
        SeckillRequest request = new SeckillRequest();
        request.setRequestId(requestId);
        request.setUserId(1L);
        request.setGoodsId(3000000000L);
        request.setReservedAt(now().minusMinutes(3));
        request.setCreatedAt(now().minusMinutes(2));
        SeckillOrderMessage body = new SeckillOrderMessage();
        body.setMessageId(String.format("%032x", number + 100));
        body.setRequestId(requestId);
        body.setUserId(1L);
        body.setGoodsId(3000000000L);
        SeckillMessageOutbox message = new SeckillMessageOutbox();
        message.setMessageId(body.getMessageId());
        message.setRequestId(requestId);
        message.setPayload(json.writeValueAsString(body));
        message.setNextAttemptAt(now().minusMinutes(2));
        message.setCreatedAt(now().minusMinutes(2));
        new TransactionTemplate(transactions).execute(status -> {
            requests.insertProcessing(request);
            outbox.insertPending(message);
            return null;
        });
        return message;
    }

    private void awaitStatus(SeckillMessageOutbox message, OutboxStatus expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            if (outbox.selectByMessageId(message.getMessageId()).getStatus() == expected.getCode()) { return; }
            Thread.sleep(20);
        }
        assertThat(outbox.selectByMessageId(message.getMessageId()).getStatus()).isEqualTo(expected.getCode());
    }

    private void makeDue(SeckillMessageOutbox message) {
        jdbc.update("UPDATE seckill_message_outbox SET next_attempt_at = ? WHERE message_id = ?",
                now().minusSeconds(1), message.getMessageId());
    }

    private SeckillMessagePublishJob retryJob() { return new SeckillMessagePublishJob(outbox, publisher, properties); }

    private static Binding orderBinding() {
        return BindingBuilder.bind(new Queue(RabbitMqConfig.ORDER_QUEUE))
                .to(new DirectExchange(RabbitMqConfig.ORDER_EXCHANGE)).with(RabbitMqConfig.ORDER_ROUTING_KEY);
    }

    private static void assertWireMessage(SeckillMessageOutbox sent, Message received) {
        assertThat(received).isNotNull();
        assertThat(new String(received.getBody(), StandardCharsets.UTF_8)).isEqualTo(sent.getPayload());
        assertThat(received.getMessageProperties().getMessageId()).isEqualTo(sent.getMessageId());
        assertThat(received.getMessageProperties().getCorrelationId()).isEqualTo(sent.getRequestId());
        assertThat(received.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
    }

    private static LocalDateTime now() { return LocalDateTime.now(ZoneId.of("Asia/Shanghai")); }
}
