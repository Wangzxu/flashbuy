package com.flashbuy.common;

/**
 * 订单状态；当前下单阶段仅使用待支付，支付和关闭流程后续实现。
 *
 * @author Wangzxu
 */
public enum OrderStatus {

    UNPAID(0),
    PAID(1),
    CLOSED(2);

    private final int code;

    OrderStatus(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
