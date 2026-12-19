package com.flashbuy.common;

/** CONFIRMED 仅表示发送到 MQ 已确认，不表示订单创建成功。 */
public enum OutboxStatus {

    PENDING(0),
    SENDING(1),
    CONFIRMED(2),
    REVIEW_REQUIRED(3);

    private final int code;

    OutboxStatus(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    public static OutboxStatus fromCode(int code) {
        for (OutboxStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的消息发送状态：" + code);
    }
}
