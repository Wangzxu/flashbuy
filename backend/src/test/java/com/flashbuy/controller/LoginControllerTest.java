package com.flashbuy.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(20001))
                    .andExpect(jsonPath("$.data").isEmpty());
        }
    }

    @Test
    void disabledDatabaseAccountIsRejected() throws Exception {
        mvc.perform(post("/login/do_login")
                        .param("mobile", "13800000002").param("password", "Test123456"))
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
}
