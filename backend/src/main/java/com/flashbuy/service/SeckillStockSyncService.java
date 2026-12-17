package com.flashbuy.service;

import com.flashbuy.common.RetryBackoff;
import com.flashbuy.common.SeckillStockMutationStatus;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.entity.SeckillStockSyncTask;
import com.flashbuy.mapper.OrderMapper;
import com.flashbuy.mapper.SeckillStockSyncTaskMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 任务行锁与Lua状态机共同保证重试幂等；仅执行已经确定的动作，不猜测事务结果。 */
@Slf4j
@Service
public class SeckillStockSyncService {
    private final SeckillStockSyncTaskMapper tasks;
    private final OrderMapper orders;
    private final SeckillStockService stock;

    public SeckillStockSyncService(SeckillStockSyncTaskMapper tasks, OrderMapper orders, SeckillStockService stock) {
        this.tasks = tasks;
        this.orders = orders;
        this.stock = stock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void sync(String requestId) {
        SeckillStockSyncTask task = tasks.selectForUpdate(requestId);
        if (task == null || task.getStatus() != SeckillStockSyncTask.PENDING) {
            return;
        }
        if (requestId == null || !requestId.matches("[0-9a-f]{32}")
                || task.getUserId() == null || task.getUserId() <= 0
                || task.getGoodsId() == null || task.getGoodsId() <= 0) {
            fail(task, SeckillStockSyncTask.BLOCKED, "INVALID_TASK");
            return;
        }
        OrderInfo order = orders.selectOrderByRequestId(requestId);
        boolean confirm = SeckillStockSyncTask.CONFIRM.equals(task.getAction());
        boolean release = SeckillStockSyncTask.RELEASE.equals(task.getAction());
        if ((confirm && (order == null || !order.getId().equals(task.getOrderId())
                || !order.getUserId().equals(task.getUserId()) || !order.getGoodsId().equals(task.getGoodsId()))
                || release && (order != null || task.getOrderId() != null) || !confirm && !release)) {
            fail(task, SeckillStockSyncTask.BLOCKED, "DATABASE_STATE_CONFLICT");
            return;
        }
        SeckillStockMutationStatus result;
        try {
            result = confirm
                    ? stock.confirm(task.getUserId(), task.getGoodsId(), requestId, task.getOrderId())
                    : stock.release(task.getUserId(), task.getGoodsId(), requestId);
        } catch (RuntimeException exception) {
            fail(task, SeckillStockSyncTask.PENDING, exception.getClass().getSimpleName());
            log.error("库存{}异常，保留任务重试，requestId={}", task.getAction(), requestId, exception);
            return;
        }
        if (result == SeckillStockMutationStatus.SUCCESS || result == SeckillStockMutationStatus.ALREADY_APPLIED) {
            requireOne(tasks.markDone(requestId));
        } else {
            fail(task, result == SeckillStockMutationStatus.NOT_READY
                    ? SeckillStockSyncTask.PENDING : SeckillStockSyncTask.BLOCKED, result.name());
        }
    }

    private void fail(SeckillStockSyncTask task, int status, String error) {
        requireOne(tasks.recordFailure(task.getRequestId(), status,
                RetryBackoff.nextAttemptAt(task.getAttempts()), error));
        if (status == SeckillStockSyncTask.BLOCKED) {
            log.error("库存同步任务冲突，停止自动重试，requestId={}, action={}, error={}",
                    task.getRequestId(), task.getAction(), error);
        }
    }

    private void requireOne(int rows) {
        if (rows != 1) throw new DataIntegrityViolationException("下单库存同步任务更新失败");
    }
}
