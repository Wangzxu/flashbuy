package com.flashbuy.config;

import com.flashbuy.mapper.OrderCancelStockTaskMapper;
import com.flashbuy.service.OrderCancelStockSyncService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;

/** 扫描数据库持久任务；进程重启后仍可继续，多个实例通过任务行锁和Lua去重。 */
@Slf4j
@Component
@EnableScheduling
@ConditionalOnProperty(name = "flashbuy.cancel-stock-sync.enabled", havingValue = "true", matchIfMissing = true)
public class OrderCancelStockRetryJob {
    private final OrderCancelStockTaskMapper tasks;
    private final OrderCancelStockSyncService syncService;

    public OrderCancelStockRetryJob(OrderCancelStockTaskMapper tasks, OrderCancelStockSyncService syncService) {
        this.tasks = tasks;
        this.syncService = syncService;
    }

    @Scheduled(fixedDelayString = "${flashbuy.cancel-stock-sync.interval-ms:5000}",
            initialDelayString = "${flashbuy.cancel-stock-sync.initial-delay-ms:10000}")
    public void retryPending() {
        try {
            for (Long orderId : tasks.selectDueOrderIds(LocalDateTime.now(ZoneId.of("Asia/Shanghai")), 50)) {
                try {
                    syncService.sync(orderId);
                } catch (RuntimeException exception) {
                    log.error("取消库存任务执行失败，orderId={}", orderId, exception);
                }
            }
        } catch (RuntimeException exception) {
            log.error("取消库存任务扫描失败", exception);
        }
    }
}
