package com.flashbuy.config;

import com.flashbuy.mapper.SeckillMessageOutboxMapper;
import com.flashbuy.message.SeckillMessagePublisher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Slf4j
@Component
@EnableScheduling
@ConditionalOnProperty(name = {"flashbuy.mq.enabled", "flashbuy.mq.publisher-job-enabled"},
        havingValue = "true", matchIfMissing = true)
public class SeckillMessagePublishJob {
    private final SeckillMessageOutboxMapper outbox;
    private final SeckillMessagePublisher publisher;
    private final SeckillMqProperties properties;

    public SeckillMessagePublishJob(SeckillMessageOutboxMapper outbox, SeckillMessagePublisher publisher,
                                    SeckillMqProperties properties) {
        this.outbox = outbox;
        this.publisher = publisher;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${flashbuy.mq.interval-ms:5000}",
            initialDelayString = "${flashbuy.mq.initial-delay-ms:10000}")
    public void retryPending() {
        try {
            for (String messageId : outbox.selectDueMessageIds(
                    LocalDateTime.now(ZoneId.of("Asia/Shanghai")), properties.getBatchSize())) {
                try {
                    publisher.publish(messageId);
                } catch (RuntimeException failure) {
                    log.error("MQ发送任务失败，messageId={}", messageId, failure);
                }
            }
        } catch (RuntimeException failure) {
            log.error("MQ发送任务扫描失败", failure);
        }
    }
}
