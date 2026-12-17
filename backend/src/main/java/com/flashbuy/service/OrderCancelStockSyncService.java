package com.flashbuy.service;

import com.flashbuy.common.SeckillStockMutationStatus;
import com.flashbuy.common.RetryBackoff;
import com.flashbuy.entity.OrderCancelStockTask;
import com.flashbuy.mapper.OrderCancelStockTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 只同步已提交的取消任务；任务行锁串行化同一订单的重试，Lua处理超时后的重复调用。 */
@Slf4j
@Service
public class OrderCancelStockSyncService {
    private final OrderCancelStockTaskMapper tasks;
    private final SeckillStockService stock;

    public OrderCancelStockSyncService(OrderCancelStockTaskMapper tasks, SeckillStockService stock) {
        this.tasks = tasks;
        this.stock = stock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void sync(Long orderId) {
        OrderCancelStockTask task = tasks.selectForUpdate(orderId);
        if (task == null || task.getStatus() != OrderCancelStockTask.PENDING) {
            return;
        }
        SeckillStockMutationStatus result;
        try {
            result = stock.restoreCancelledOrderStock(task.getUserId(), task.getGoodsId(),
                    task.getOrderId(), task.getGoodsCount());
        } catch (RuntimeException exception) {
            // Redis超时也可能已经加回；重试依靠Lua里的订单标记去重。
            recordFailure(task, OrderCancelStockTask.PENDING, exception.getClass().getSimpleName());
            log.error("取消库存同步异常，保留任务重试，orderId={}", orderId, exception);
            return;
        }
        if (result == SeckillStockMutationStatus.SUCCESS
                || result == SeckillStockMutationStatus.ALREADY_APPLIED) {
            requireOne(tasks.markDone(orderId));
        } else {
            // 缓存未就绪可以重试；数据冲突需人工核对，不反复盲目加库存。
            int status = result == SeckillStockMutationStatus.NOT_READY
                    ? OrderCancelStockTask.PENDING : OrderCancelStockTask.BLOCKED;
            recordFailure(task, status, result.name());
            log.error("取消库存同步未完成，orderId={}, result={}, taskStatus={}", orderId, result, status);
        }
    }

    private void recordFailure(OrderCancelStockTask task, int status, String error) {
        requireOne(tasks.recordFailure(task.getOrderId(), status,
                RetryBackoff.nextAttemptAt(task.getAttempts()), error));
    }

    private void requireOne(int rows) {
        if (rows != 1) {
            throw new DataIntegrityViolationException("取消库存任务状态更新失败");
        }
    }
}
