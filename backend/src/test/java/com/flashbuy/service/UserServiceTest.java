package com.flashbuy.service;

import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.exception.LoginException;
import com.flashbuy.service.model.LoginResult;
import com.flashbuy.dto.LoginDto;
import com.flashbuy.entity.MiaoshaUser;
import com.flashbuy.mapper.UserMapper;
import com.flashbuy.service.impl.UserServiceImpl;
import com.flashbuy.vo.UserVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UserServiceTest {
    private final UserMapper mapper = mock(UserMapper.class);
    private final LoginTokenService tokens = mock(LoginTokenService.class);
    private final UserServiceImpl service = new UserServiceImpl(mapper, tokens);

    @BeforeEach
    void setUp() {
        when(tokens.issueToken(1L)).thenReturn("0123456789abcdef0123456789abcdef");
    }

    @Test
    void correctPasswordReturnsUserWithoutPassword() {
        when(mapper.getUserByMobile("13800000001")).thenReturn(user(1));
        LoginResult response = service.login(login("Test123456"));
        assertThat(response).isNotNull();
        assertThat(response.getUser().getMobile()).isEqualTo("13800000001");
        assertThat(response.getUser().getId()).isEqualTo(1L);
        assertThat(response.getToken()).isEqualTo("0123456789abcdef0123456789abcdef");
    }

    @Test
    void missingUserAndWrongPasswordHaveSameFailure() {
        LoginException missing = assertThrows(LoginException.class,
                () -> service.login(login("Test123456")));
        when(mapper.getUserByMobile("13800000001")).thenReturn(user(1));
        LoginException wrong = assertThrows(LoginException.class,
                () -> service.login(login("Wrong123456")));
        assertThat(missing).isNotNull();
        assertThat(wrong).isNotNull();
        assertThat(missing.getError()).isEqualTo(wrong.getError());
        assertThat(missing.getMessage()).isEqualTo(wrong.getMessage());
        verify(tokens, never()).issueToken(anyLong());
    }

    @Test
    void disabledAndUnknownStatusCannotLogin() {
        for (Integer status : new Integer[]{0, null, 9}) {
            when(mapper.getUserByMobile("13800000001")).thenReturn(user(status));
            LoginException error = assertThrows(LoginException.class,
                    () -> service.login(login("Test123456")));
            assertThat(error.getError()).isEqualTo(ResultStatusOrder.ACCOUNT_DISABLED);
        }
        verify(tokens, never()).issueToken(anyLong());
    }

    @Test
    void profileReadsCurrentAccountStatusAndRevokesDisabledSession() {
        when(tokens.getUserId("token")).thenReturn(1L);
        when(mapper.getUserById(1L)).thenReturn(user(1));
        assertThat(service.getCurrentUser("token").getId()).isEqualTo(1L);
        when(mapper.getUserById(1L)).thenReturn(user(0));
        LoginException error = assertThrows(LoginException.class,
                () -> service.getCurrentUser("token"));
        assertThat(error.getError()).isEqualTo(ResultStatusOrder.LOGIN_EXPIRED);
        verify(tokens).revoke("token");
    }

    @Test
    void expiredTokenDoesNotQueryDatabase() {
        when(tokens.getUserId("missing")).thenReturn(null);
        assertThrows(LoginException.class, () -> service.getCurrentUser("missing"));
        verifyNoInteractions(mapper);
    }

    @Test
    void deletedUserRevokesSession() {
        when(tokens.getUserId("token")).thenReturn(1L);
        assertThrows(LoginException.class, () -> service.getCurrentUser("token"));
        verify(tokens).revoke("token");
    }

    private LoginDto login(String password) {
        LoginDto dto = new LoginDto();
        dto.setMobile("13800000001");
        dto.setPassword(password);
        return dto;
    }

    private MiaoshaUser user(Integer status) {
        MiaoshaUser user = new MiaoshaUser();
        user.setId(1L);
        user.setMobile("13800000001");
        user.setNickname("测试用户一");
        user.setPasswordHash("$2a$10$04WY3rv3DMGQbqBGHA.SK.l4DizWrIR97P4Exc7kb399E9Lgy7LJG");
        user.setStatus(status);
        return user;
    }
}
