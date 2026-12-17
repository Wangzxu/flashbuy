package com.flashbuy.service;

import com.flashbuy.vo.SeckillOrderVo;

import javax.validation.constraints.NotNull;
import javax.validation.constraints.Positive;

public interface SeckillOrderService {

    SeckillOrderVo createOrder(Long userId, Long goodsId);

}
