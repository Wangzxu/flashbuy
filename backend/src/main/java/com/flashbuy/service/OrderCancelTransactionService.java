package com.flashbuy.service;

import com.flashbuy.common.OrderStatus;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.entity.OrderCancelStockTask;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.exception.OrderException;
import com.flashbuy.mapper.GoodsMapper;
import com.flashbuy.mapper.OrderCancelStockTaskMapper;
import com.flashbuy.mapper.OrderMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;

/** 取消订单的纯数据库事务；返回到外层时已提交并释放数据库连接。 */
@Service
public class OrderCancelTransactionService {
    private final OrderMapper orders;
    private final GoodsMapper goods;
    private final OrderCancelStockTaskMapper tasks;

    public OrderCancelTransactionService(OrderMapper orders, GoodsMapper goods, OrderCancelStockTaskMapper tasks) {
        this.orders = orders;
        this.goods = goods;
        this.tasks = tasks;
    }

    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long orderId, Long userId) {
        if (orderId == null || orderId <= 0) {
            throw new OrderException(ResultStatusOrder.PARAM_ERROR);
        }
        OrderInfo order = orders.selectOrderForUpdate(orderId, userId);
        if (order == null) {
            throw new OrderException(ResultStatusOrder.ORDER_NOT_EXIST);
        }
        if (order.getStatus() == OrderStatus.CLOSED.getCode()) {
            return;
        }
        if (order.getStatus() != OrderStatus.UNPAID.getCode()) {
            throw new OrderException(ResultStatusOrder.ORDER_CANNOT_CANCEL);
        }
        if (orders.closeUnpaidOrder(orderId, userId) != 1) {
            throw new DataIntegrityViolationException("订单状态更新失败");
        }
        if (goods.restoreStock(order.getGoodsId(), order.getGoodsCount()) != 1) {
            throw new DataIntegrityViolationException("库存恢复失败");
        }
        OrderCancelStockTask task = new OrderCancelStockTask();
        task.setOrderId(orderId);
        task.setUserId(userId);
        task.setGoodsId(order.getGoodsId());
        task.setGoodsCount(order.getGoodsCount());
        task.setNextAttemptAt(LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
        if (tasks.insertTask(task) != 1) {
            throw new DataIntegrityViolationException("取消库存任务创建失败");
        }
    }
}
