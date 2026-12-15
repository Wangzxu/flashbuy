package com.flashbuy.service.impl;

import com.flashbuy.common.OrderStatus;
import com.flashbuy.common.PageResult;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.dto.OrderListDto;
import com.flashbuy.entity.Goods;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.exception.OrderException;
import com.flashbuy.mapper.GoodsMapper;
import com.flashbuy.mapper.OrderMapper;
import com.flashbuy.service.OrderService;
import com.flashbuy.vo.OrderDetailVo;
import com.flashbuy.vo.OrderListVo;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 查询订单快照，并从基础商品中补充图片。
 *
 * @author Wangzxu
 */
@Service
public class OrderServiceImpl implements OrderService {

    private final OrderMapper orderMapper;
    private final GoodsMapper goodsMapper;

    public OrderServiceImpl(OrderMapper orderMapper, GoodsMapper goodsMapper) {
        this.orderMapper = orderMapper;
        this.goodsMapper = goodsMapper;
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
     * 删除自己的对应订单
     *
     * @param orderId
     * @param userId
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteOrder(Long orderId, Long userId) {
        if(orderId == null || orderId <= 0) {
            throw new OrderException(ResultStatusOrder.PARAM_ERROR);
        }
        OrderInfo order = orderMapper.selectOrderForUpdate(orderId, userId);
        if (order == null) {
            throw new OrderException(ResultStatusOrder.ORDER_NOT_EXIST);
        }
        if (order.getStatus() == OrderStatus.CLOSED.getCode()) {
            return;
        }
        if (order.getStatus() != OrderStatus.UNPAID.getCode()) {
            throw new OrderException(ResultStatusOrder.ORDER_CANNOT_CANCEL);
        }

        int rowsOrder = orderMapper.closeUnpaidOrder(orderId, userId);
        if (rowsOrder != 1) {
            throw new DataIntegrityViolationException("订单状态更新失败");
        }
        Long goodsId = order.getGoodsId();
        int rowsStock = goodsMapper.restoreStock(goodsId, order.getGoodsCount());
        if (rowsStock != 1) {
            throw new DataIntegrityViolationException("库存恢复失败");
        }

        return;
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
