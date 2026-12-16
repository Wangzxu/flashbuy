package com.flashbuy.service;

import com.flashbuy.common.SeckillReserveStatus;

/** @author Wangzxu */
public interface SeckillStockService {

    /**
     * 原子检查活动、资格并预扣一件库存。
     * requestId由服务端生成，传入32位小写十六进制UUID。
     * SUCCESS才表示新预扣成功；REQUEST_ALREADY_RESERVED不能直接当成新请求再创建订单。
     * Redis调用异常可能发生在脚本已执行之后，调用方必须保留同一个requestId用于核对。
     */
    SeckillReserveStatus reserve(Long userId, Long goodsId, String requestId);
}
