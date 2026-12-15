package com.flashbuy.exception;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.controller.OrderController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** @author Wangzxu */
@RestControllerAdvice(assignableTypes = OrderController.class)
public class OrderExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(OrderExceptionHandler.class);

    @ExceptionHandler(OrderException.class)
    public ResponseEntity<ApiResponse<Void>> businessFailure(OrderException exception) {
        HttpStatus status = exception.getStatus() == ResultStatusOrder.ORDER_NOT_EXIST
                ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(ApiResponse.fail(exception.getStatus()));
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, BindException.class})
    public ResponseEntity<ApiResponse<Void>> invalidOrderId() {
        return ResponseEntity.badRequest().body(ApiResponse.fail(ResultStatusOrder.PARAM_ERROR));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiResponse<Void>> databaseFailure(DataAccessException exception) {
        logger.error("订单详情查询数据库操作失败", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail(ResultStatusOrder.SYSTEM_DB_ERROR));
    }
}
