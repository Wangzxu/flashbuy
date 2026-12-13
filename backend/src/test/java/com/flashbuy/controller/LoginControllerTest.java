package com.flashbuy.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import com.flashbuy.util.RedisUtil;
import com.flashbuy.common.RedisKeys;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import javax.servlet.http.Cookie;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;
import org.springframework.http.MediaType;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:login;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
@Sql(statements = {
        "DROP TABLE IF EXISTS miaosha_user",
        "CREATE TABLE miaosha_user (id BIGINT PRIMARY KEY, mobile VARCHAR(11) UNIQUE, password_hash VARCHAR(255), nickname VARCHAR(64), status INT, create_time TIMESTAMP)",
        "INSERT INTO miaosha_user VALUES (1, '13800000001', '$2a$10$04WY3rv3DMGQbqBGHA.SK.l4DizWrIR97P4Exc7kb399E9Lgy7LJG', '测试用户一', 1, CURRENT_TIMESTAMP)",
        "INSERT INTO miaosha_user VALUES (2, '13800000002', '$2a$10$lQs.zL9reOfgB32opL4L..qeL0uzRHQFad.X2/TAlaMDm1C7eMjXi', '测试用户二', 0, CURRENT_TIMESTAMP)"
})
class LoginControllerTest {
    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @MockBean
    private RedisUtil redis;
    private final Map<String, String> sessions = new ConcurrentHashMap<>();

    @BeforeEach
    void configureSessions() {
        sessions.clear();
        when(redis.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(call -> sessions.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null);
        when(redis.get(anyString())).thenAnswer(call -> sessions.get(call.getArgument(0)));
        when(redis.delete(anyString())).thenAnswer(call -> sessions.remove(call.getArgument(0)) != null);
    }

    @Test
    void jsonLoginQueriesDatabaseAndReturnsSafeUser() throws Exception {
        mvc.perform(post("/login/do_login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mobile\":\"13800000001\",\"password\":\"Test123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.id").value(1))
                .andExpect(jsonPath("$.data.nickname").value("测试用户一"))
                .andExpect(jsonPath("$.data.status").value(1))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.data.password").doesNotExist());
    }

    @Test
    void formLoginAcceptsUnhashedPassword() throws Exception {
        mvc.perform(post("/login/do_login")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("mobile", "13800000001").param("password", "Test123456"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void invalidCredentialsAreRejected() throws Exception {
        for (String mobile : new String[]{"13800000001", "13900000000"}) {
            mvc.perform(post("/login/do_login")
                            .param("mobile", mobile).param("password", "Wrong123456"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(20001))
                    .andExpect(jsonPath("$.data").isEmpty());
        }
    }

    @Test
    void disabledDatabaseAccountIsRejected() throws Exception {
        mvc.perform(post("/login/do_login")
                        .param("mobile", "13800000002").param("password", "Test123456"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.code").value(20002))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void invalidFormInputReturnsUnifiedBadRequest() throws Exception {
        for (String mobile : new String[]{"", "invalid", "13800000001' OR '1'='1"}) {
            mvc.perform(post("/login/do_login")
                            .param("mobile", mobile).param("password", "Test123456"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(10000));
        }
        mvc.perform(post("/login/do_login").param("mobile", "13800000001"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10000));
    }

    @Test
    void missingAndInvalidJsonReturnUnifiedBadRequest() throws Exception {
        for (String body : new String[]{"{}", "{", "{\"mobile\":\"13800000001\",\"password\":\"\"}"}) {
            mvc.perform(post("/login/do_login").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(10000));
        }
    }

    @Test
    void loginPageIsAvailable() throws Exception {
        mvc.perform(get("/login/to_login"))
                .andExpect(status().isOk()).andExpect(view().name("login"));
    }

    @Test
    void cookieLoginRoundTripThenExpiredSessionReturns401() throws Exception {
        String token = loginAndGetToken();
        assertThat(sessions.get(RedisKeys.loginToken(token))).isEqualTo("1");
        mvc.perform(get("/user/me").cookie(new Cookie("token", token)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(1))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist());
        sessions.clear();
        mvc.perform(get("/user/me").cookie(new Cookie("token", token)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(40102))
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")));
    }

    @Test
    void missingAndForgedCookiesAreRejected() throws Exception {
        mvc.perform(get("/user/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/user/me").cookie(new Cookie("token", "forged")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void disablingAccountAfterLoginRevokesSession() throws Exception {
        String token = loginAndGetToken();
        jdbc.update("UPDATE miaosha_user SET status=0 WHERE id=1");
        mvc.perform(get("/user/me").cookie(new Cookie("token", token)))
                .andExpect(status().isUnauthorized());
        assertThat(sessions).doesNotContainKey(RedisKeys.loginToken(token));
    }

    @Test
    void redisFailureIsUnavailableNotExpired() throws Exception {
        String token = loginAndGetToken();
        when(redis.get(anyString())).thenThrow(new RedisConnectionFailureException("test outage"));
        mvc.perform(get("/user/me").cookie(new Cookie("token", token)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(10009))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void logoutRevokesOnlyCurrentSessionAndRejectsItsOldToken() throws Exception {
        String firstToken = loginAndGetToken();
        String secondToken = loginAndGetToken();
        mvc.perform(post("/login/logout").cookie(new Cookie("token", firstToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")));
        assertThat(sessions).doesNotContainKey(RedisKeys.loginToken(firstToken));
        assertThat(sessions).containsKey(RedisKeys.loginToken(secondToken));
        mvc.perform(get("/user/me").cookie(new Cookie("token", firstToken)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/user/me").cookie(new Cookie("token", secondToken)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(1));
    }

    @Test
    void logoutWithoutCookieAndRepeatedLogoutAreSuccessful() throws Exception {
        mvc.perform(post("/login/logout"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")));
        String expired = "0123456789abcdef0123456789abcdef";
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/login/logout").cookie(new Cookie("token", expired)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        }
    }

    @Test
    void logoutRedisFailureDoesNotClearCookieOrReportSuccess() throws Exception {
        String token = loginAndGetToken();
        when(redis.delete(anyString())).thenThrow(new RedisConnectionFailureException("test outage"));
        mvc.perform(post("/login/logout").cookie(new Cookie("token", token)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(10009))
                .andExpect(header().doesNotExist("Set-Cookie"));
        assertThat(sessions).containsKey(RedisKeys.loginToken(token));
    }

    private String loginAndGetToken() throws Exception {
        MvcResult result = mvc.perform(post("/login/do_login")
                        .param("mobile", "13800000001").param("password", "Test123456"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.token").doesNotExist()).andReturn();
        String cookie = result.getResponse().getHeader("Set-Cookie");
        assertThat(cookie).contains("HttpOnly", "SameSite=Lax", "Path=/", "Max-Age=1800");
        String token = cookie.substring("token=".length(), cookie.indexOf(';'));
        assertThat(token).matches("[a-f0-9]{32}");
        return token;
    }
}
