package com.flashbuy.service;

import com.flashbuy.entity.SeckillTxContext;
import com.flashbuy.vo.SeckillOrderVo;

public interface MiaoshaService {

    public SeckillOrderVo seckill(Long userId, Long goodsId, String requestId, SeckillTxContext context);

}
