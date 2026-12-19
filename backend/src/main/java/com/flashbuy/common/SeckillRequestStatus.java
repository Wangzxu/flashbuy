package com.flashbuy.common;

/** 秒杀请求的业务状态；与消息发送状态、订单支付状态分别管理。 */
public enum SeckillRequestStatus {

    PROCESSING(0),
    SUCCESS(1),
    FAILED(2),
    REVIEW_REQUIRED(3);

    private final int code;

    SeckillRequestStatus(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    public static SeckillRequestStatus fromCode(int code) {
        for (SeckillRequestStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的秒杀请求状态：" + code);
    }
}
