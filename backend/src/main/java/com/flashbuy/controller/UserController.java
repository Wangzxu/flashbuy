package com.flashbuy.controller;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.LoginConstants;
import com.flashbuy.service.UserService;
import com.flashbuy.vo.UserVo;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** @author Wangzxu */
@RestController
@RequestMapping("/user")
public class UserController {
    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping("/me")
    public ApiResponse<UserVo> me(
            @CookieValue(value = LoginConstants.COOKIE_NAME, required = false) String token) {
        return ApiResponse.success(userService.getCurrentUser(token));
    }
}
