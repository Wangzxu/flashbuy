package com.flashbuy.mapper;

import com.flashbuy.common.OutboxStatus;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.common.SeckillRequestStatus;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.entity.SeckillMessageOutbox;
import com.flashbuy.entity.SeckillRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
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

/** 真实 MyBatis XML + 隔离 H2，验证异步下单的持久化边界，不连接 MQ。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:seckill-mq-mapper;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@Sql(scripts = "/sql/seckill-mapper.sql", config = @SqlConfig(encoding = "UTF-8"))
class SeckillMqMapperTest {

    private static final long GOODS_ID = 3000000000L;
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 18, 10, 0, 0, 123000000);
    @Autowired private SeckillRequestMapper requests;
    @Autowired private SeckillMessageOutboxMapper outbox;
    @Autowired private OrderMapper orders;
    @Autowired private PlatformTransactionManager transactions;

    @Test
    void insertsProcessingRequestAndOnlyOwnerCanReadIt() {
        SeckillRequest request = request(1);
        request.setStatus(SeckillRequestStatus.SUCCESS.getCode());
        assertThat(requests.insertProcessing(request)).isEqualTo(1);
        SeckillRequest stored = requests.selectByRequestIdAndUserId(id(1), 1L);
        assertThat(stored.getUserId()).isEqualTo(1L);
        assertThat(stored.getGoodsId()).isEqualTo(GOODS_ID);
        assertThat(stored.getStatus()).isEqualTo(SeckillRequestStatus.PROCESSING.getCode());
        assertThat(stored.getReservedAt()).isEqualTo(NOW.minusSeconds(1));
        assertThat(stored.getCreatedAt()).isEqualTo(NOW);
        assertThat(stored.getUpdatedAt()).isEqualTo(NOW);
        assertThat(stored.getOrderId()).isNull();
        assertThat(stored.getFailureCode()).isNull();
        assertThat(requests.selectByRequestIdAndUserId(id(1), 2L)).isNull();
        assertThat(requests.selectByRequestIdAndUserId(id(99), 1L)).isNull();
        new TransactionTemplate(transactions).execute(status -> {
            assertThat(requests.selectForUpdate(id(1)).getRequestId()).isEqualTo(id(1));
            assertThat(requests.selectForUpdate(id(99))).isNull();
            return null;
        });
    }

    @Test
    void duplicateRequestCannotOverwriteOwnershipOrResult() {
        requests.insertProcessing(request(1));
        requests.markFailed(id(1), 1L, GOODS_ID, 40008, "售罄", NOW);
        SeckillRequest duplicate = request(1);
        duplicate.setUserId(2L);
        assertThatThrownBy(() -> requests.insertProcessing(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);
        SeckillRequest stored = requests.selectByRequestIdAndUserId(id(1), 1L);
        assertThat(stored.getStatus()).isEqualTo(SeckillRequestStatus.FAILED.getCode());
        assertThat(stored.getFailureCode()).isEqualTo(40008);
    }

    @Test
    void successRequiresMatchingOrderAndCannotBeOverwritten() {
        requests.insertProcessing(request(1));
        OrderInfo wrongRequest = order(2, 1L);
        requests.insertProcessing(request(3));
        OrderInfo wrongOwner = order(3, 2L);
        assertThat(requests.markSuccess(id(1), 1L, GOODS_ID, wrongRequest.getId(), NOW)).isZero();
        assertThat(requests.markSuccess(id(3), 1L, GOODS_ID, wrongOwner.getId(), NOW)).isZero();
        OrderInfo matching = order(1, 1L);
        assertThat(requests.markSuccess(id(1), 2L, GOODS_ID, matching.getId(), NOW)).isZero();
        assertThat(requests.markSuccess(id(1), 1L, 999L, matching.getId(), NOW)).isZero();
        assertThat(requests.markSuccess(id(1), 1L, GOODS_ID, matching.getId(), NOW)).isEqualTo(1);
        assertThat(requests.markSuccess(id(1), 1L, GOODS_ID, matching.getId(), NOW)).isZero();
        assertThat(requests.markFailed(id(1), 1L, GOODS_ID, 40008, "迟到失败", NOW)).isZero();
        assertThat(requests.markReviewRequired(id(1), 1L, GOODS_ID, "迟到异常", NOW)).isZero();
        SeckillRequest stored = requests.selectByRequestIdAndUserId(id(1), 1L);
        assertThat(stored.getStatus()).isEqualTo(SeckillRequestStatus.SUCCESS.getCode());
        assertThat(stored.getOrderId()).isEqualTo(matching.getId());
        assertThat(stored.getFailureCode()).isNull();
    }

    @Test
    void failedRequestNeedsBusinessCodeAndCannotHaveCommittedOrder() {
        requests.insertProcessing(request(1));
        assertThat(requests.markFailed(id(1), 1L, GOODS_ID, null, "无错误码", NOW)).isZero();
        assertThat(requests.markFailed(id(1), 1L, GOODS_ID, 0, "成功码", NOW)).isZero();
        assertThat(requests.markFailed(id(1), 2L, GOODS_ID, 40008, "错误用户", NOW)).isZero();
        assertThat(requests.markFailed(id(1), 1L, 999L, 40008, "错误商品", NOW)).isZero();
        order(1, 1L);
        assertThat(requests.markFailed(id(1), 1L, GOODS_ID, 40008, "已有订单", NOW)).isZero();
        requests.insertProcessing(request(2));
        assertThat(requests.markFailed(id(2), 1L, GOODS_ID,
                ResultStatusOrder.STOCK_NOT_ENOUGH.getCode(), "售罄", NOW.plusSeconds(1))).isEqualTo(1);
        assertThat(requests.markFailed(id(2), 1L, GOODS_ID, 40009, "覆盖结果", NOW)).isZero();
        assertThat(requests.markReviewRequired(id(2), 1L, GOODS_ID, "覆盖结果", NOW)).isZero();
        SeckillRequest stored = requests.selectByRequestIdAndUserId(id(2), 1L);
        assertThat(stored.getStatus()).isEqualTo(SeckillRequestStatus.FAILED.getCode());
        assertThat(stored.getLastError()).isEqualTo("售罄");
        assertThat(stored.getUpdatedAt()).isEqualTo(NOW.plusSeconds(1));
    }

    @Test
    void reviewBlocksLateSuccessAndFailure() {
        requests.insertProcessing(request(1));
        assertThat(requests.markReviewRequired(id(1), 2L, GOODS_ID, "错误用户", NOW)).isZero();
        assertThat(requests.markReviewRequired(id(1), 1L, GOODS_ID, "需要核对", NOW)).isEqualTo(1);
        OrderInfo order = order(1, 1L);
        assertThat(requests.markSuccess(id(1), 1L, GOODS_ID, order.getId(), NOW)).isZero();
        assertThat(requests.markFailed(id(1), 1L, GOODS_ID, 40008, "覆盖结果", NOW)).isZero();
        assertThat(requests.selectByRequestIdAndUserId(id(1), 1L).getStatus())
                .isEqualTo(SeckillRequestStatus.REVIEW_REQUIRED.getCode());
    }

    @Test
    void requestAndMessageRollBackTogetherWhenOutboxInsertFails() {
        insertMessage(1, 11, NOW);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(status -> {
            requests.insertProcessing(request(2));
            outbox.insertPending(message(2, 11, NOW));
            return null;
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(requests.selectByRequestIdAndUserId(id(2), 1L)).isNull();
        assertThat(outbox.selectByRequestId(id(2))).isNull();
        assertThat(outbox.selectByMessageId(id(11)).getRequestId()).isEqualTo(id(1));
    }

    @Test
    void outboxRequiresRequestAndOnlyOneMessagePerRequest() {
        assertThatThrownBy(() -> outbox.insertPending(message(1, 11, NOW)))
                .isInstanceOf(DataIntegrityViolationException.class);
        insertMessage(1, 11, NOW);
        assertThatThrownBy(() -> outbox.insertPending(message(1, 12, NOW)))
                .isInstanceOf(DataIntegrityViolationException.class);
        SeckillMessageOutbox stored = outbox.selectByRequestId(id(1));
        assertThat(stored.getMessageId()).isEqualTo(id(11));
        assertThat(stored.getStatus()).isEqualTo(OutboxStatus.PENDING.getCode());
        assertThat(stored.getAttempts()).isZero();
        assertThat(stored.getPayload()).isEqualTo(message(1, 11, NOW).getPayload());
        assertThat(stored.getCreatedAt()).isEqualTo(NOW);
        assertThat(stored.getUpdatedAt()).isEqualTo(NOW);
        assertThat(outbox.selectByMessageId(id(99))).isNull();
    }

    @Test
    void dueScanOrdersAndLimitsMessagesAndClaimHonorsLease() {
        insertMessage(1, 11, NOW);
        insertMessage(2, 12, NOW.minusSeconds(1));
        insertMessage(3, 13, NOW.plusSeconds(1));
        assertThat(outbox.selectDueMessageIds(NOW, 1)).containsExactly(id(12));
        assertThat(outbox.selectDueMessageIds(NOW, 10)).containsExactly(id(12), id(11));
        assertThat(outbox.claimForSend(id(13), 0, NOW, NOW.plusSeconds(30))).isZero();
        assertThat(outbox.claimForSend(id(11), 0, NOW, NOW)).isZero();
        assertThat(outbox.claimForSend(id(11), 1, NOW, NOW.plusSeconds(30))).isZero();
        assertThat(outbox.claimForSend(id(11), 0, NOW, NOW.plusSeconds(30))).isEqualTo(1);
        assertThat(outbox.selectDueMessageIds(NOW, 10)).containsExactly(id(12));
        assertThat(outbox.selectDueMessageIds(NOW.plusSeconds(30), 10))
                .containsExactly(id(12), id(13), id(11));
    }

    @Test
    void expiredLeaseCanBeReclaimedButOldCallbacksCannotChangeNewAttempt() {
        insertMessage(1, 11, NOW);
        assertThat(outbox.claimForSend(id(11), 0, NOW, NOW.plusSeconds(30))).isEqualTo(1);
        assertThat(outbox.claimForSend(id(11), 1, NOW.plusSeconds(29), NOW.plusSeconds(60))).isZero();
        assertThat(outbox.claimForSend(id(11), 1, NOW.plusSeconds(30), NOW.plusSeconds(60))).isEqualTo(1);
        assertThat(outbox.markConfirmed(id(11), 1, NOW.plusSeconds(31))).isZero();
        assertThat(outbox.recordFailure(id(11), 1, NOW.plusSeconds(40), "旧回调", NOW)).isZero();
        assertThat(outbox.markReviewRequired(id(11), 1, "旧回调", NOW)).isZero();
        assertThat(outbox.markConfirmed(id(11), 2, NOW.plusSeconds(31))).isEqualTo(1);
        assertThat(outbox.recordFailure(id(11), 2, NOW.plusSeconds(40), "迟到失败", NOW)).isZero();
        assertThat(outbox.claimForSend(id(11), 2, NOW.plusMinutes(2), NOW.plusMinutes(3))).isZero();
        assertThat(outbox.selectDueMessageIds(NOW.plusMinutes(3), 10)).isEmpty();
        assertThat(outbox.selectByMessageId(id(11)).getStatus()).isEqualTo(OutboxStatus.CONFIRMED.getCode());
        assertThat(requests.selectByRequestIdAndUserId(id(1), 1L).getStatus())
                .isEqualTo(SeckillRequestStatus.PROCESSING.getCode());
    }

    @Test
    void failureSchedulesRetryAndRetainsSameMessageBody() {
        insertMessage(1, 11, NOW);
        assertThat(outbox.markConfirmed(id(11), 0, NOW)).isZero();
        assertThat(outbox.recordFailure(id(11), 0, NOW.plusSeconds(5), "未抢占", NOW)).isZero();
        outbox.claimForSend(id(11), 0, NOW, NOW.plusSeconds(30));
        assertThat(outbox.recordFailure(id(11), 1, NOW.plusSeconds(5), "确认超时", NOW)).isEqualTo(1);
        assertThat(outbox.selectDueMessageIds(NOW.plusSeconds(4), 10)).isEmpty();
        assertThat(outbox.selectDueMessageIds(NOW.plusSeconds(5), 10)).containsExactly(id(11));
        SeckillMessageOutbox failed = outbox.selectByMessageId(id(11));
        assertThat(failed.getAttempts()).isEqualTo(1);
        assertThat(failed.getLastError()).isEqualTo("确认超时");
        assertThat(failed.getPayload()).isEqualTo(message(1, 11, NOW).getPayload());
        assertThat(outbox.claimForSend(id(11), 1, NOW.plusSeconds(5), NOW.plusSeconds(35))).isEqualTo(1);
        assertThat(outbox.markConfirmed(id(11), 2, NOW.plusSeconds(6))).isEqualTo(1);
        assertThat(outbox.selectByMessageId(id(11)).getLastError()).isNull();
    }

    @Test
    void reviewStopsAutomaticSendingWithoutChangingPurchaseResult() {
        insertMessage(1, 11, NOW);
        outbox.claimForSend(id(11), 0, NOW, NOW.plusSeconds(30));
        assertThat(outbox.markReviewRequired(id(11), 1, "消息内容冲突", NOW)).isEqualTo(1);
        assertThat(outbox.markConfirmed(id(11), 1, NOW)).isZero();
        assertThat(outbox.selectDueMessageIds(NOW.plusDays(1), 10)).isEmpty();
        assertThat(outbox.selectByMessageId(id(11)).getStatus()).isEqualTo(OutboxStatus.REVIEW_REQUIRED.getCode());
        assertThat(requests.selectByRequestIdAndUserId(id(1), 1L).getStatus())
                .isEqualTo(SeckillRequestStatus.PROCESSING.getCode());
    }

    @Test
    void concurrentSendersClaimSameAttemptOnlyOnce() throws Exception {
        insertMessage(1, 11, NOW);
        ExecutorService executor = Executors.newFixedThreadPool(12);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 12; i++) {
                results.add(executor.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待并发启动超时");
                    }
                    return outbox.claimForSend(id(11), 0, NOW, NOW.plusSeconds(30));
                }));
            }
            start.countDown();
            int claimed = 0;
            for (Future<Integer> result : results) {
                claimed += result.get(10, TimeUnit.SECONDS);
            }
            assertThat(claimed).isEqualTo(1);
            assertThat(outbox.selectByMessageId(id(11)).getAttempts()).isEqualTo(1);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void insertMessage(int requestNumber, int messageNumber, LocalDateTime dueAt) {
        new TransactionTemplate(transactions).execute(status -> {
            requests.insertProcessing(request(requestNumber));
            outbox.insertPending(message(requestNumber, messageNumber, dueAt));
            return null;
        });
    }

    private SeckillRequest request(int number) {
        SeckillRequest request = new SeckillRequest();
        request.setRequestId(id(number));
        request.setUserId(1L);
        request.setGoodsId(GOODS_ID);
        request.setReservedAt(NOW.minusSeconds(1));
        request.setCreatedAt(NOW);
        return request;
    }

    private SeckillMessageOutbox message(int requestNumber, int messageNumber, LocalDateTime dueAt) {
        SeckillMessageOutbox message = new SeckillMessageOutbox();
        message.setMessageId(id(messageNumber));
        message.setRequestId(id(requestNumber));
        message.setPayload("{\"messageId\":\"" + id(messageNumber) + "\",\"requestId\":\""
                + id(requestNumber) + "\",\"userId\":1,\"goodsId\":" + GOODS_ID + "}");
        message.setNextAttemptAt(dueAt);
        message.setCreatedAt(NOW);
        return message;
    }

    private OrderInfo order(int requestNumber, Long userId) {
        OrderInfo order = new OrderInfo();
        order.setRequestId(id(requestNumber));
        order.setUserId(userId);
        order.setGoodsId(GOODS_ID);
        order.setGoodsName("异步订单夹具");
        order.setGoodsCount(1);
        order.setGoodsPrice(new BigDecimal("19.90"));
        order.setStatus(0);
        order.setCreateTime(NOW);
        orders.insertOrder(order);
        return order;
    }

    private static String id(int number) {
        return String.format("%032x", number);
    }
}
