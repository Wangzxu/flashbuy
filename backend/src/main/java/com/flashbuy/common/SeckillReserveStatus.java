package com.flashbuy.common;

/**
 * 预扣Lua的内部返回值，与HTTP业务错误码分别定义。
 *
 * @author Wangzxu
 */
public enum SeckillReserveStatus {

    SUCCESS(0),
    NOT_READY(1),
    NOT_STARTED(2),
    ENDED(3),
    SOLD_OUT(4),
    USER_ALREADY_RESERVED(5),
    REQUEST_ALREADY_RESERVED(6),
    REQUEST_FINISHED(7),
    INVALID_ARGUMENT(8);

    private final long code;

    SeckillReserveStatus(long code) {
        this.code = code;
    }

    public long getCode() {
        return code;
    }

    public static SeckillReserveStatus fromCode(long code) {
        for (SeckillReserveStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知的预扣结果：" + code);
    }
}
