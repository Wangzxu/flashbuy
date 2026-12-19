package com.flashbuy.service;

import com.flashbuy.common.OutboxStatus;
import com.flashbuy.common.RetryBackoff;
import com.flashbuy.config.SeckillMqProperties;
import com.flashbuy.entity.SeckillMessageOutbox;
import com.flashbuy.entity.SeckillRequest;
import com.flashbuy.mapper.SeckillMessageOutboxMapper;
import com.flashbuy.mapper.SeckillRequestMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;

/** 短数据库事务。网络发送在此 Bean 的事务提交之后执行。 */
@Slf4j
@Service
@ConditionalOnProperty(name = "flashbuy.mq.enabled", havingValue = "true", matchIfMissing = true)
public class SeckillOutboxStore {
    private final SeckillMessageOutboxMapper outbox;
    private final SeckillRequestMapper requests;
    private final SeckillMqProperties properties;

    public SeckillOutboxStore(SeckillMessageOutboxMapper outbox, SeckillRequestMapper requests,
                              SeckillMqProperties properties) {
        this.outbox = outbox;
        this.requests = requests;
        this.properties = properties;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SeckillMessageOutbox claim(String messageId) {
        SeckillMessageOutbox message = outbox.selectByMessageId(messageId);
        if (message == null) {
            return null;
        }
        LocalDateTime now = now();
        int previous = message.getAttempts();
        LocalDateTime leaseUntil = now.plusSeconds(properties.getLeaseSeconds());
        if (outbox.claimForSend(messageId, previous, now, leaseUntil) != 1) {
            return null;
        }
        message.setAttempts(previous + 1);
        message.setStatus(OutboxStatus.SENDING.getCode());
        message.setNextAttemptAt(leaseUntil);
        return message;
    }

    public SeckillRequest findRequest(String requestId, Long userId) {
        return requests.selectByRequestIdAndUserId(requestId, userId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void confirmed(SeckillMessageOutbox message) {
        int changed = outbox.markConfirmed(message.getMessageId(), message.getAttempts(), now());
        log.debug("MQ确认记录，messageId={}, attempt={}, changed={}",
                message.getMessageId(), message.getAttempts(), changed);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failed(SeckillMessageOutbox message, String reason) {
        if (message.getAttempts() >= properties.getMaxAttempts()) {
            int changed = outbox.markReviewRequired(message.getMessageId(), message.getAttempts(),
                    shorten("自动发送达到上限，需核对：" + reason), now());
            if (changed == 1) {
                log.error("消息发送达到自动重试上限，messageId={}, attempt={}",
                        message.getMessageId(), message.getAttempts());
            }
        } else {
            outbox.recordFailure(message.getMessageId(), message.getAttempts(),
                    RetryBackoff.nextAttemptAt(message.getAttempts() - 1), shorten(reason), now());
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reviewRequired(SeckillMessageOutbox message, String reason) {
        int changed = outbox.markReviewRequired(message.getMessageId(), message.getAttempts(), shorten(reason), now());
        if (changed == 1) {
            log.error("消息发送停止，需核对，messageId={}, attempt={}, reason={}",
                    message.getMessageId(), message.getAttempts(), reason);
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
    }

    private static String shorten(String reason) {
        String value = reason == null ? "未知发送失败" : reason;
        int length = Math.min(255, value.codePointCount(0, value.length()));
        return value.substring(0, value.offsetByCodePoints(0, length));
    }
}
