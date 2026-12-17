package com.flashbuy.service.impl;

import com.flashbuy.common.PageResult;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.dto.OrderListDto;
import com.flashbuy.entity.Goods;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.exception.OrderException;
import com.flashbuy.mapper.GoodsMapper;
import com.flashbuy.mapper.OrderMapper;
import com.flashbuy.service.OrderService;
import com.flashbuy.service.OrderCancelStockSyncService;
import com.flashbuy.service.OrderCancelTransactionService;
import com.flashbuy.vo.OrderDetailVo;
import com.flashbuy.vo.OrderListVo;
import org.springframework.stereotype.Service;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;

/**
 * 查询订单快照，并从基础商品中补充图片。
 *
 * @author Wangzxu
 */
@Service
@Slf4j
public class OrderServiceImpl implements OrderService {

    private final OrderMapper orderMapper;
    private final GoodsMapper goodsMapper;
    private final OrderCancelTransactionService cancelTransactions;
    private final OrderCancelStockSyncService cancelStockSync;

    public OrderServiceImpl(OrderMapper orderMapper, GoodsMapper goodsMapper,
                            OrderCancelTransactionService cancelTransactions, OrderCancelStockSyncService cancelStockSync) {
        this.orderMapper = orderMapper;
        this.goodsMapper = goodsMapper;
        this.cancelTransactions = cancelTransactions;
        this.cancelStockSync = cancelStockSync;
    }

    @Override
    public OrderDetailVo getOrderDetail(Long orderId, Long userId) {
        if (orderId == null || orderId <= 0) {
            throw new OrderException(ResultStatusOrder.PARAM_ERROR);
        }

        OrderInfo order = orderMapper.selectOrderByIdAndUserId(orderId, userId);
        if (order == null) {
            throw new OrderException(ResultStatusOrder.ORDER_NOT_EXIST);
        }

        OrderDetailVo detail = new OrderDetailVo();
        detail.setOrderId(order.getId());
        detail.setGoodsId(order.getGoodsId());
        detail.setGoodsName(order.getGoodsName());
        detail.setGoodsCount(order.getGoodsCount());
        detail.setGoodsPrice(order.getGoodsPrice());
        detail.setStatus(order.getStatus());
        detail.setCreateTime(order.getCreateTime());
        detail.setPayTime(order.getPayTime());

        Goods goods = goodsMapper.selectGoodsBaseById(order.getGoodsId());
        if (goods != null) {
            detail.setGoodsImg(goods.getGoodsImg());
        }
        return detail;
    }

    /**
     * 关闭订单、恢复MySQL库存并持久化Redis同步任务，事务提交后尝试同步。
     *
     * @param orderId
     * @param userId
     */
    @Override
    public void deleteOrder(Long orderId, Long userId) {
        cancelTransactions.cancel(orderId, userId);
        // 独立Bean的事务已提交；正常及重复取消都可尝试同步，任务按orderId幂等。
        try {
            cancelStockSync.sync(orderId);
        } catch (RuntimeException exception) {
            log.error("订单已取消，Redis库存待同步，orderId={}", orderId, exception);
        }
    }

    /**
     * 分页查询
     *
     * @param userId
     * @param orderListDto
     * @return
     */
    @Override
    public PageResult<OrderListVo> getOrderList(Long userId, OrderListDto orderListDto) {
        long offset =( orderListDto.getPage() - 1L)*orderListDto.getSize();
        long total = orderMapper.countOrdersByUserId(userId);
        List<OrderInfo> orderInfos = orderMapper.selectOrderPage(userId, offset, orderListDto.getSize());
        List<OrderListVo> orderListVos = new ArrayList<>();
        for (OrderInfo orderInfo : orderInfos) {
            OrderListVo orderListVo = new OrderListVo();
            orderListVo.setOrderId(orderInfo.getId());
            orderListVo.setGoodsName(orderInfo.getGoodsName());
            orderListVo.setGoodsCount(orderInfo.getGoodsCount());
            orderListVo.setGoodsPrice(orderInfo.getGoodsPrice());
            orderListVo.setStatus(orderInfo.getStatus());
            orderListVo.setCreateTime(orderInfo.getCreateTime());
            orderListVo.setGoodsId(orderInfo.getGoodsId());
            orderListVos.add(orderListVo);
        }
        return new PageResult<>(orderListVos, total, orderListDto.getPage(), orderListDto.getSize());
    }
}
