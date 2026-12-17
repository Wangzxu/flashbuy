package com.flashbuy.service.impl;

import com.flashbuy.common.OrderStatus;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.entity.MiaoshaOrder;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.entity.SeckillTxContext;
import com.flashbuy.entity.SeckillStockSyncTask;
import com.flashbuy.exception.SeckillException;
import com.flashbuy.mapper.GoodsMapper;
import com.flashbuy.mapper.MiaoshaOrderMapper;
import com.flashbuy.mapper.OrderMapper;
import com.flashbuy.mapper.SeckillStockSyncTaskMapper;
import com.flashbuy.service.MiaoshaService;
import com.flashbuy.vo.GoodsVo;
import com.flashbuy.vo.SeckillOrderVo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * @author w'z'x
 * @version 1.0
 * @description: 秒杀服务实现类
 * @date 2026/12/14 20:40
 */
@Service
public class MiaoshaServiceImpl implements MiaoshaService {

    @Autowired
    private MiaoshaOrderMapper miaoshaOrderMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private GoodsMapper goodsMapper;
    @Autowired
    private SeckillStockSyncTaskMapper stockTasks;


    @Override
    @Transactional(rollbackFor = Exception.class)
    public SeckillOrderVo seckill(Long userId, Long goodsId, String requestId, SeckillTxContext context) {
        // 注入事务执行的结果
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        context.setCompletionStatus(status);
                    }
                });

        // 查商品、检查活动时间
        GoodsVo goods = goodsMapper.selectGoodsById(goodsId);
        if (goods == null) {
            throw new SeckillException(ResultStatusOrder.SECKILL_GOODS_NOT_FOUND);
        }
        LocalDateTime now = LocalDateTime.now();

        if (now.isBefore(goods.getStartDate())) {
            throw new SeckillException(
                    ResultStatusOrder.SECKILL_NOT_STARTED);
        }

        if (!now.isBefore(goods.getEndDate())) {
            throw new SeckillException(
                    ResultStatusOrder.SECKILL_ENDED);
        }
        // 查是否重复购买
        MiaoshaOrder miaoshaOrder = miaoshaOrderMapper.selectMiaoshaOrder(userId, goodsId);
        if (miaoshaOrder != null) {
            throw new SeckillException(ResultStatusOrder.REPEAT_SECKILL);
        }
        // 扣库存
        int  success = goodsMapper.reduceStock(goodsId);
        if (success == 0) {
            throw new SeckillException(ResultStatusOrder.STOCK_NOT_ENOUGH);
        }
        // 插入订单；数据库异常保留原样向上抛出，由事务回滚和异常处理器处理。
        OrderInfo orderInfo = new OrderInfo();
        orderInfo.setRequestId(requestId);
        orderInfo.setUserId(userId);
        orderInfo.setGoodsId(goodsId);
        orderInfo.setGoodsName(goods.getGoodsName());
        orderInfo.setGoodsPrice(goods.getMiaoshaPrice());
        orderInfo.setGoodsCount(1);
        orderInfo.setStatus(OrderStatus.UNPAID.getCode());
        orderInfo.setCreateTime(now);

        orderMapper.insertOrder(orderInfo);

        // 插入秒杀购买记录
        miaoshaOrder = new MiaoshaOrder();
        miaoshaOrder.setUserId(userId);
        miaoshaOrder.setGoodsId(goodsId);
        miaoshaOrder.setOrderId(orderInfo.getId());
        try {
            miaoshaOrderMapper.insertMiaoshaOrder(miaoshaOrder);
        } catch (DuplicateKeyException e) {
            // 初次查询可能使用旧快照；锁定查询读取最新记录，确认是否真的重复购买。
            MiaoshaOrder existing;
            try {
                existing = miaoshaOrderMapper.selectMiaoshaOrderForUpdate(userId, goodsId);
            } catch (DataAccessException lookupFailure) {
                e.addSuppressed(lookupFailure);
                throw e;
            }
            if (existing != null) {
                throw new SeckillException(ResultStatusOrder.REPEAT_SECKILL, e);
            }
            // 例如 uk_order_id 冲突，且用户没有购买记录，应按数据库故障处理。
            throw e;
        }

        // 确认任务与订单一起提交；提交后即使进程退出也能由定时任务补确认。
        SeckillStockSyncTask task = new SeckillStockSyncTask();
        task.setRequestId(requestId);
        task.setUserId(userId);
        task.setGoodsId(goodsId);
        task.setOrderId(orderInfo.getId());
        task.setNextAttemptAt(LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
        if (stockTasks.insertConfirmTask(task) != 1) {
            throw new DataIntegrityViolationException("库存确认任务创建失败");
        }

        // 返回订单 ID
        SeckillOrderVo seckillOrderVo = new SeckillOrderVo();
        seckillOrderVo.setOrderId(orderInfo.getId());
        return  seckillOrderVo;
    }
}
