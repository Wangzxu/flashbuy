package com.flashbuy.controller;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.PageResult;
import com.flashbuy.dto.OrderListDto;
import com.flashbuy.service.OrderService;
import com.flashbuy.vo.OrderDetailVo;
import com.flashbuy.vo.OrderListVo;
import org.springframework.web.bind.annotation.*;

import javax.validation.Valid;

/** @author Wangzxu */
@RestController
@RequestMapping("/order")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @GetMapping("/detail/{orderId}")
    public ApiResponse<OrderDetailVo> getOrderDetail(
            @PathVariable("orderId") Long orderId,
            @RequestAttribute("loginUserId") Long userId) {
        return ApiResponse.success(orderService.getOrderDetail(orderId, userId));
    }

    @PostMapping("/cancel/{orderId}")
    public ApiResponse<Void> cancelOrder(
            @PathVariable("orderId") Long orderId,
            @RequestAttribute("loginUserId") Long userId
    ){
        orderService.deleteOrder(orderId, userId);
        return ApiResponse.success(null);
    }

    @GetMapping("/list")
    public ApiResponse<PageResult<OrderListVo>> getOrderList(
            @RequestAttribute("loginUserId") Long userId,
            @Valid @ModelAttribute OrderListDto orderListDto
    ){
        return ApiResponse.success(orderService.getOrderList(userId, orderListDto));
    }
}
