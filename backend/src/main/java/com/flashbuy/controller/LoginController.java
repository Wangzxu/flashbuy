package com.flashbuy.controller;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.dto.LoginDto;
import com.flashbuy.service.UserService;
import com.flashbuy.vo.UserVo;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.*;

import javax.validation.Valid;

/**
 * 校验账号密码，返回用户信息；登录态在后续阶段实现。
 */
@RestController
@RequestMapping("/login")
public class LoginController {
    private final UserService userService;

    public LoginController(UserService userService) {
        this.userService = userService;
    }

    /** 登录页面使用表单参数。 */
    @PostMapping("/do_login")
    public ApiResponse<UserVo> login(@Valid @ModelAttribute LoginDto dto) {
        return userService.login(dto);
    }

    /** 也支持 Apifox/Postman 提交 JSON。 */
    @PostMapping(value = "/do_login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<UserVo> loginJson(@Valid @RequestBody LoginDto dto) {
        return userService.login(dto);
    }

    @ExceptionHandler({BindException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<ApiResponse<Void>> invalidInput(Exception exception) {
        return ResponseEntity.badRequest().body(ApiResponse.fail(ResultStatusOrder.PARAM_ERROR));
    }
}
