package com.flashbuy.exception;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.controller.LoginController;
import com.flashbuy.controller.UserController;
import com.flashbuy.util.LoginCookieSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/** 登录失败与基础设施故障分别返回 401 和 503。 @author Wangzxu */
@RestControllerAdvice(assignableTypes = {LoginController.class, UserController.class})
public class LoginExceptionHandler {
    private static final Logger logger = LoggerFactory.getLogger(LoginExceptionHandler.class);
    private final LoginCookieSupport cookies;

    public LoginExceptionHandler(LoginCookieSupport cookies) {
        this.cookies = cookies;
    }

    @ExceptionHandler(LoginException.class)
    public ResponseEntity<ApiResponse<Void>> authenticationFailure(
            LoginException exception, HttpServletRequest request, HttpServletResponse response) {
        if (exception.getError() == ResultStatusOrder.LOGIN_EXPIRED) {
            cookies.clear(request, response);
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResponse.fail(exception.getError()));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiResponse<Void>> dependencyFailure(DataAccessException exception) {
        logger.error("登录服务依赖不可用", exception);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse.fail(ResultStatusOrder.SERVICE_UNAVAILABLE));
    }
}
