package com.flashbuy.util;

import com.flashbuy.common.LoginConstants;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.time.Duration;

/** @author Wangzxu */
@Component
public class LoginCookieSupport {
    public void write(String token, HttpServletRequest request, HttpServletResponse response) {
        set(token, LoginConstants.TTL, request, response);
    }

    public void clear(HttpServletRequest request, HttpServletResponse response) {
        set("", Duration.ZERO, request, response);
    }

    private void set(String token, Duration ttl,
                     HttpServletRequest request, HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(LoginConstants.COOKIE_NAME, token)
                .httpOnly(true).secure(request.isSecure()).sameSite("Lax")
                .path("/").maxAge(ttl).build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
