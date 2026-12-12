package com.flashbuy.common;

/**
 * @author w'z'x
 * @version 1.0
 * @description: 接口返回类
 * @date 2026/12/12 21:08
 */
public class ApiResponse<T> {

    private final int code;
    private final String message;
    private final T data;

    private ApiResponse(int code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(0, "成功", data);
    }

    public static <T> ApiResponse<T> fail(ResultStatusOrder error) {
        return new ApiResponse<>(
                error.getCode(),
                error.getMessage(),
                null
        );
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public T getData() {
        return data;
    }
}