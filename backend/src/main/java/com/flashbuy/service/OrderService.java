package com.flashbuy.service;

import com.flashbuy.common.PageResult;
import com.flashbuy.dto.OrderListDto;
import com.flashbuy.vo.OrderDetailVo;
import com.flashbuy.vo.OrderListVo;

import javax.validation.Valid;

/** @author Wangzxu */
public interface OrderService {

    /** 查询当前用户自己的订单详情。 */
    OrderDetailVo getOrderDetail(Long orderId, Long userId);

    /**
     * 取消自己的待支付订单；提交后同步Redis库存，失败保留持久任务重试。
     */
    void deleteOrder(Long orderId, Long userId);

    /**
     * 分页查询
     * @param userId
     * @param orderListDto
     * @return
     */
    PageResult<OrderListVo> getOrderList(Long userId, @Valid OrderListDto orderListDto);
}
