package com.flashbuy.service.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.flashbuy.vo.UserVo;

/** 登录业务结果，token 由 Controller 写入 Cookie。 @author Wangzxu */
public class LoginResult {
    private final UserVo user;
    private final String token;

    public LoginResult(UserVo user, String token) {
        this.user = user;
        this.token = token;
    }

    public UserVo getUser() {
        return user;
    }

    @JsonIgnore
    public String getToken() {
        return token;
    }
}
