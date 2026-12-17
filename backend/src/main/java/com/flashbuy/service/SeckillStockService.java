package com.flashbuy.service;

import com.flashbuy.common.SeckillReserveStatus;
import com.flashbuy.common.SeckillStockMutationStatus;

/** @author Wangzxu */
public interface SeckillStockService {

    /**
     * 原子检查活动、资格并预扣一件库存。
     * requestId由服务端生成，传入32位小写十六进制UUID。
     * SUCCESS才表示新预扣成功；REQUEST_ALREADY_RESERVED不能直接当成新请求再创建订单。
     * Redis调用异常可能发生在脚本已执行之后，调用方必须保留同一个requestId用于核对。
     */
    SeckillReserveStatus reserve(Long userId, Long goodsId, String requestId);

    /**
     * 数据库事务确定提交成功后确认预扣，orderId为order_info.id。
     * 同请求、同订单重复确认返回ALREADY_APPLIED，不再修改库存。
     * Redis异常时保留原requestId和orderId重试确认，不能据此释放预扣。
     */
    SeckillStockMutationStatus confirm(Long userId, Long goodsId, String requestId, Long orderId);

    /**
     * 仅在确定本次数据库事务已回滚、不会再提交时释放预扣。
     * 同请求重复释放不重复加库存；已确认的请求拒绝释放。
     * 提交结果不明、调用超时、已创建订单的取消均不能直接调用本方法。
     */
    SeckillStockMutationStatus release(Long userId, Long goodsId, String requestId);

    /** 已提交的取消订单恢复库存，按orderId幂等；保留用户限购资格，不调用普通release。 */
    SeckillStockMutationStatus restoreCancelledOrderStock(Long userId, Long goodsId, Long orderId, Integer goodsCount);
}
