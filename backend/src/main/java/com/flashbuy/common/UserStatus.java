package com.flashbuy.common;

/**
 * 账号是否允许正常使用；白名单资格单独判断。
 *
 * @author Wangzxu
 */
public enum UserStatus {

    DISABLED(0, "禁用"),
    ENABLED(1, "正常");

    private final int code;
    private final String description;

    UserStatus(int code, String description) {
        this.code = code;
        this.description = description;
    }

    public int getCode() {
        return code;
    }

    public String getDescription() {
        return description;
    }

    public boolean matches(Integer status) {
        return status != null && code == status;
    }
}
