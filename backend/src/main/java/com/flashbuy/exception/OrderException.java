package com.flashbuy.exception;

import com.flashbuy.common.ResultStatusOrder;

import java.util.Objects;

/** @author Wangzxu */
public class OrderException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ResultStatusOrder status;

    public OrderException(ResultStatusOrder status) {
        super(Objects.requireNonNull(status, "错误状态不能为空").getMessage());
        this.status = status;
    }

    public ResultStatusOrder getStatus() {
        return status;
    }
}
