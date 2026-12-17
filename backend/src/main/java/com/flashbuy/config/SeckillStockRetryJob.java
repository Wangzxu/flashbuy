package com.flashbuy.config;

import com.flashbuy.mapper.SeckillStockSyncTaskMapper;
import com.flashbuy.service.SeckillStockSyncService;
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
@ConditionalOnProperty(name = "flashbuy.seckill-stock-sync.enabled", havingValue = "true", matchIfMissing = true)
public class SeckillStockRetryJob {
    private final SeckillStockSyncTaskMapper tasks;
    private final SeckillStockSyncService sync;

    public SeckillStockRetryJob(SeckillStockSyncTaskMapper tasks, SeckillStockSyncService sync) {
        this.tasks = tasks;
        this.sync = sync;
    }

    @Scheduled(fixedDelayString = "${flashbuy.seckill-stock-sync.interval-ms:5000}",
            initialDelayString = "${flashbuy.seckill-stock-sync.initial-delay-ms:10000}")
    public void retryPending() {
        try {
            for (String requestId : tasks.selectDueRequestIds(LocalDateTime.now(ZoneId.of("Asia/Shanghai")), 50)) {
                try {
                    sync.sync(requestId);
                } catch (RuntimeException exception) {
                    log.error("下单库存同步任务执行失败，requestId={}", requestId, exception);
                }
            }
        } catch (RuntimeException exception) {
            log.error("下单库存同步任务扫描失败", exception);
        }
    }
}
