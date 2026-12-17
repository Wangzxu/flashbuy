package com.flashbuy.service.impl;

import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.common.SeckillReserveStatus;
import com.flashbuy.common.SeckillStockMutationStatus;
import com.flashbuy.entity.SeckillTxContext;
import com.flashbuy.exception.SeckillException;
import com.flashbuy.service.MiaoshaService;
import com.flashbuy.service.SeckillOrderService;
import com.flashbuy.service.SeckillStockService;
import com.flashbuy.service.SeckillStockSyncService;
import com.flashbuy.service.SeckillReleaseTaskService;
import com.flashbuy.vo.SeckillOrderVo;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;

import java.util.UUID;

/**
 * @description: 编排Redis预扣、数据库下单事务及持久库存同步
 * @author w'z'x
 * @date 2026/12/17 16:14
 * @version 1.0
 */
@Slf4j
@Service
public class SeckillOrderServiceImpl implements SeckillOrderService {
    @Autowired
    MiaoshaService miaoshaService;

    @Autowired
    SeckillStockService seckillStockService;
    @Autowired
    SeckillStockSyncService stockSync;
    @Autowired
    SeckillReleaseTaskService releaseTasks;

    @Override
    public SeckillOrderVo createOrder(Long userId, Long goodsId) {
        String requestId = UUID.randomUUID()
                .toString()
                .replace("-", "");

        // 预扣
        SeckillReserveStatus stockStatus;
        try {
            stockStatus = seckillStockService.reserve(
                    userId, goodsId, requestId);
        } catch (DataAccessException e) {
            // 超时可能发生在预扣成功之后，不能直接释放。
            log.error("Redis预扣结果不明，userId={}, goodsId={}, requestId={}",
                    userId, goodsId, requestId, e);

            throw new SeckillException(
                    ResultStatusOrder.SERVICE_UNAVAILABLE, e);
        }

        switch (stockStatus) {
            case SUCCESS:
                break;

            case SOLD_OUT:
                throw new SeckillException(
                        ResultStatusOrder.STOCK_NOT_ENOUGH);

            case NOT_STARTED:
                throw new SeckillException(
                        ResultStatusOrder.SECKILL_NOT_STARTED);

            case ENDED:
                throw new SeckillException(
                        ResultStatusOrder.SECKILL_ENDED);

            case USER_ALREADY_RESERVED:
                throw new SeckillException(
                        ResultStatusOrder.REPEAT_SECKILL);

            case NOT_READY:
            case REQUEST_ALREADY_RESERVED:
            case REQUEST_FINISHED:
                // 已有请求状态需要核对，不能再次直接创建订单。
                throw new SeckillException(
                        ResultStatusOrder.SERVICE_UNAVAILABLE);

            case INVALID_ARGUMENT:
            default:
                throw new SeckillException(
                        ResultStatusOrder.SYSTEM_ERROR);
        }

        // MYSQL构建订单
        SeckillOrderVo seckill;
        SeckillTxContext context = new SeckillTxContext();
        try {
            seckill = miaoshaService.seckill(userId, goodsId, requestId, context);
        }catch (RuntimeException e){
            int status = context.getCompletionStatus();
            if(status == TransactionSynchronization.STATUS_ROLLED_BACK){
                // 先持久化确定的释放动作，再尝试Redis；重启后仍可扫描到任务。
                try {
                    releaseTasks.createAfterRollback(userId, goodsId, requestId, context);
                } catch (DataAccessException persistenceFailure) {
                    e.addSuppressed(persistenceFailure);
                    log.error("确定回滚但释放任务未能落库，尝试直接释放；失败需人工核对，requestId={}",
                            requestId, persistenceFailure);
                    releaseWithoutTask(userId, goodsId, requestId, e);
                    throw e;
                } catch (RuntimeException taskConflict) {
                    e.addSuppressed(taskConflict);
                    log.error("释放任务校验失败，禁止直接释放，requestId={}", requestId, taskConflict);
                    throw e;
                }
                try {
                    stockSync.sync(requestId);
                } catch (RuntimeException syncFailure) {
                    e.addSuppressed(syncFailure);
                    log.error("释放同步异常，持久任务保留待重试，requestId={}", requestId, syncFailure);
                }
            } else {
                log.error("下单事务结果未确定，不创建释放任务，requestId={}", requestId, e);
            }
            throw e;
        }
        if (seckill == null) {
            throw new SeckillException(ResultStatusOrder.SYSTEM_ERROR);
        }

        // 正常结束，redis启动confirm
        // 此时MySQL已经提交。
        try {
            stockSync.sync(requestId);
        } catch (RuntimeException confirmException) {
            log.error("订单已提交，确认任务保留待重试，requestId={}, orderId={}",
                    requestId, seckill.getOrderId(), confirmException);
        }


        return seckill;
    }

    private void releaseWithoutTask(Long userId, Long goodsId, String requestId, RuntimeException original) {
        try {
            SeckillStockMutationStatus result = seckillStockService.release(userId, goodsId, requestId);
            if (result != SeckillStockMutationStatus.SUCCESS && result != SeckillStockMutationStatus.ALREADY_APPLIED) {
                log.error("释放任务落库失败且直接释放未完成，需核对，requestId={}, result={}", requestId, result);
            }
        } catch (RuntimeException releaseFailure) {
            original.addSuppressed(releaseFailure);
            log.error("释放任务与Redis均失败，需核对，requestId={}", requestId, releaseFailure);
        }
    }
}
