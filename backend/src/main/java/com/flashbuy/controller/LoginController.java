package com.flashbuy.controller;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.LoginConstants;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.dto.LoginDto;
import com.flashbuy.service.LoginTokenService;
import com.flashbuy.service.UserService;
import com.flashbuy.vo.UserVo;
import com.flashbuy.service.model.LoginResult;
import com.flashbuy.util.LoginCookieSupport;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.*;

import javax.validation.Valid;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 校验账号密码，创建 Redis 登录态，通过 Cookie 返回 token。
 */
@RestController
@RequestMapping("/login")
public class LoginController {
    private final UserService userService;
    private final LoginCookieSupport cookies;
    private final LoginTokenService loginTokenService;

    public LoginController(UserService userService,
                           LoginCookieSupport cookies,
                           LoginTokenService loginTokenService) {
        this.userService = userService;
        this.cookies = cookies;
        this.loginTokenService = loginTokenService;
    }

    /** 登录页面使用表单参数。 */
    @PostMapping("/do_login")
    public ApiResponse<UserVo> login(@Valid @ModelAttribute LoginDto dto,
                                     HttpServletRequest request, HttpServletResponse response) {
        return finishLogin(dto, request, response);
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@CookieValue(value = LoginConstants.COOKIE_NAME, required = false) String token,
                                      HttpServletRequest request, HttpServletResponse response) {
        loginTokenService.revoke(token);
        cookies.clear(request, response);

        return ApiResponse.success(null);
    }


    /** 也支持 Apifox/Postman 提交 JSON。 */
    @PostMapping(value = "/do_login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<UserVo> loginJson(@Valid @RequestBody LoginDto dto,
                                         HttpServletRequest request, HttpServletResponse response) {
        return finishLogin(dto, request, response);
    }

    private ApiResponse<UserVo> finishLogin(LoginDto dto,
                                            HttpServletRequest request, HttpServletResponse response) {
        LoginResult result = userService.login(dto);
        cookies.write(result.getToken(), request, response);
        return ApiResponse.success(result.getUser());
    }

    @ExceptionHandler({BindException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<ApiResponse<Void>> invalidInput(Exception exception) {
        return ResponseEntity.badRequest().body(ApiResponse.fail(ResultStatusOrder.PARAM_ERROR));
    }
}
