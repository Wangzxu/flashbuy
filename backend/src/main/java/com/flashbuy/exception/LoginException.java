package com.flashbuy.exception;

import com.flashbuy.common.ResultStatusOrder;

/** @author Wangzxu */
public class LoginException extends RuntimeException {
    private final ResultStatusOrder error;

    public LoginException(ResultStatusOrder error) {
        super(error.getMessage());
        this.error = error;
    }

    public ResultStatusOrder getError() {
        return error;
    }
}
