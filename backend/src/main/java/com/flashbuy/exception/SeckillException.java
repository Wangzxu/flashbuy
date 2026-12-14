package com.flashbuy.exception;

import com.flashbuy.common.ResultStatusOrder;

import java.util.Objects;

/**
 * 秒杀业务异常。继承运行时异常，让失败请求触发事务回滚。
 *
 * @author Wangzxu
 */
public class SeckillException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ResultStatusOrder status;

    public SeckillException(ResultStatusOrder status) {
        this(status, null);
    }

    /** 转换数据库异常时保留原始原因，便于定位问题。 */
    public SeckillException(ResultStatusOrder status, Throwable cause) {
        super(Objects.requireNonNull(status, "错误状态不能为空").getMessage(), cause);
        this.status = status;
    }

    public ResultStatusOrder getStatus() {
        return status;
    }
}
