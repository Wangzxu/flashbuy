package com.flashbuy.interceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.LoginConstants;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.service.LoginTokenService;
import com.flashbuy.util.LoginCookieSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.WebUtils;

import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * @author w'z'x
 * @version 1.0
 * @description: TODO
 * @date 2026/12/13 17:31
 */
@Component
public class LoginInterceptor implements HandlerInterceptor {

    @Autowired
    LoginTokenService loginTokenService;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    LoginCookieSupport loginCookieSupport;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        Cookie cookie = WebUtils.getCookie(request, LoginConstants.COOKIE_NAME);
        Long userId ;
        String token = cookie == null ? null : cookie.getValue();
        try {
            userId = loginTokenService.getUserId(token);
        }catch (DataAccessException exception){
            return reject(response, 503, ResultStatusOrder.SERVICE_UNAVAILABLE);
        }

        if(userId == null){
            loginCookieSupport.clear(request, response);
            return reject(response, 401,ResultStatusOrder.LOGIN_EXPIRED );
        }


        request.setAttribute("loginUserId", userId);
        return true;
    }

    private boolean reject(HttpServletResponse response,
                           int httpStatus,
                           ResultStatusOrder error) throws Exception {

        response.setStatus(httpStatus);
        response.setContentType("application/json;charset=UTF-8");

        objectMapper.writeValue(
                response.getWriter(),
                ApiResponse.fail(error)
        );

        return false;
    }
}
