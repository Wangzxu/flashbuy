package com.flashbuy.exception;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.controller.MiaoshaController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 秒杀接口的业务错误、参数错误和数据库故障分别处理。
 *
 * @author Wangzxu
 */
@RestControllerAdvice(assignableTypes = MiaoshaController.class)
public class SeckillExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(SeckillExceptionHandler.class);

    @ExceptionHandler(SeckillException.class)
    public ResponseEntity<ApiResponse<Void>> handle(SeckillException exception) {
        ResultStatusOrder result = exception.getStatus();
        HttpStatus httpStatus = HttpStatus.BAD_REQUEST;
        if (result == ResultStatusOrder.SERVICE_UNAVAILABLE) {
            httpStatus = HttpStatus.SERVICE_UNAVAILABLE;
        } else if (result == ResultStatusOrder.SYSTEM_ERROR) {
            httpStatus = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        return ResponseEntity.status(httpStatus)
                .body(ApiResponse.fail(result));
    }

    @ExceptionHandler({BindException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<ApiResponse<Void>> invalidRequest() {
        return ResponseEntity.badRequest().body(ApiResponse.fail(ResultStatusOrder.PARAM_ERROR));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiResponse<Void>> databaseFailure(DataAccessException exception) {
        logger.error("秒杀下单数据库操作失败", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail(ResultStatusOrder.SYSTEM_DB_ERROR));
    }
}
