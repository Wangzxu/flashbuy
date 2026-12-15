package com.flashbuy.common;

/**
 * 订单状态；已实现下单待支付和取消关闭，支付流程后续实现。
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
