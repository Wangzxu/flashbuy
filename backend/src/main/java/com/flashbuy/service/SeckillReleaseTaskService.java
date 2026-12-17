package com.flashbuy.service;

import com.flashbuy.entity.SeckillStockSyncTask;
import com.flashbuy.entity.SeckillTxContext;
import com.flashbuy.mapper.OrderMapper;
import com.flashbuy.mapper.SeckillStockSyncTaskMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.util.Assert;

import java.time.LocalDateTime;
import java.time.ZoneId;

/** 只能在原下单事务确定回滚后调用；使用独立事务持久化释放意图。 */
@Service
public class SeckillReleaseTaskService {
    private final SeckillStockSyncTaskMapper tasks;
    private final OrderMapper orders;

    public SeckillReleaseTaskService(SeckillStockSyncTaskMapper tasks, OrderMapper orders) {
        this.tasks = tasks;
        this.orders = orders;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void createAfterRollback(Long userId, Long goodsId, String requestId, SeckillTxContext context) {
        Assert.state(context != null && context.getCompletionStatus() == TransactionSynchronization.STATUS_ROLLED_BACK,
                "只有确定回滚的请求可以创建释放任务");
        Assert.isTrue(requestId != null && requestId.matches("[0-9a-f]{32}"), "请求ID不合法");
        Assert.isTrue(userId != null && userId > 0 && goodsId != null && goodsId > 0, "用户或商品ID不合法");
        Assert.state(orders.selectOrderByRequestId(requestId) == null, "请求已有订单，禁止创建释放任务");
        SeckillStockSyncTask task = new SeckillStockSyncTask();
        task.setRequestId(requestId);
        task.setUserId(userId);
        task.setGoodsId(goodsId);
        task.setNextAttemptAt(LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
        tasks.insertReleaseTaskIfAbsent(task);
        SeckillStockSyncTask saved = tasks.selectForUpdate(requestId);
        Assert.state(saved != null && SeckillStockSyncTask.RELEASE.equals(saved.getAction())
                && userId.equals(saved.getUserId()) && goodsId.equals(saved.getGoodsId())
                && saved.getOrderId() == null, "已存在不同归属或动作的库存任务，禁止覆盖");
    }
}
