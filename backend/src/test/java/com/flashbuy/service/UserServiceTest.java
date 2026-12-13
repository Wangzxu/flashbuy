package com.flashbuy.service;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.dto.LoginDto;
import com.flashbuy.entity.MiaoshaUser;
import com.flashbuy.mapper.UserMapper;
import com.flashbuy.service.impl.UserServiceImpl;
import com.flashbuy.vo.UserVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class UserServiceTest {
    private final UserMapper mapper = mock(UserMapper.class);
    private final UserServiceImpl service = new UserServiceImpl();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "userMapper", mapper);
    }

    @Test
    void correctPasswordReturnsUserWithoutPassword() {
        when(mapper.getUserByMobile("13800000001")).thenReturn(user(1));
        ApiResponse<UserVo> response = service.login(login("Test123456"));
        assertThat(response).isNotNull();
        assertThat(response.getCode()).isZero();
        assertThat(response.getData().getMobile()).isEqualTo("13800000001");
        assertThat(response.getData().getId()).isEqualTo(1L);
    }

    @Test
    void missingUserAndWrongPasswordHaveSameFailure() {
        ApiResponse<UserVo> missing = service.login(login("Test123456"));
        when(mapper.getUserByMobile("13800000001")).thenReturn(user(1));
        ApiResponse<UserVo> wrong = service.login(login("Wrong123456"));
        assertThat(missing).isNotNull();
        assertThat(wrong).isNotNull();
        assertThat(missing.getCode()).isNotZero().isEqualTo(wrong.getCode());
        assertThat(missing.getMessage()).isEqualTo(wrong.getMessage());
        assertThat(wrong.getData()).isNull();
    }

    @Test
    void disabledAndUnknownStatusCannotLogin() {
        for (Integer status : new Integer[]{0, null, 9}) {
            when(mapper.getUserByMobile("13800000001")).thenReturn(user(status));
            ApiResponse<UserVo> response = service.login(login("Test123456"));
            assertThat(response).isNotNull();
            assertThat(response.getCode()).isNotZero();
            assertThat(response.getData()).isNull();
        }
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
