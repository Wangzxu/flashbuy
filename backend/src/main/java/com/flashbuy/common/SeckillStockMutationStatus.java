package com.flashbuy.common;

/** 确认、释放预扣的内部结果，不直接作为HTTP错误码。 @author Wangzxu */
public enum SeckillStockMutationStatus {

    SUCCESS(0),
    ALREADY_APPLIED(1),
    NOT_READY(2),
    NOT_FOUND(3),
    OWNER_MISMATCH(4),
    STATE_CONFLICT(5),
    INVALID_ARGUMENT(6);

    private final long code;

    SeckillStockMutationStatus(long code) {
        this.code = code;
    }

    public long getCode() {
        return code;
    }

    public static SeckillStockMutationStatus fromCode(long code) {
        for (SeckillStockMutationStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的库存变更结果：" + code);
    }
}
