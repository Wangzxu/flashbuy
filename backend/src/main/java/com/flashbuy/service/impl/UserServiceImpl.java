package com.flashbuy.service.impl;

import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.common.UserStatus;
import com.flashbuy.dto.LoginDto;
import com.flashbuy.entity.MiaoshaUser;
import com.flashbuy.mapper.UserMapper;
import com.flashbuy.exception.LoginException;
import com.flashbuy.service.LoginTokenService;
import com.flashbuy.service.model.LoginResult;
import com.flashbuy.service.UserService;
import com.flashbuy.vo.UserVo;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Service;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * @author w'z'x
 * @version 1.0
 * @description: 按手机号查询数据库并校验登录密码
 * @date 2026/12/13 15:06
 */
@Service
public class UserServiceImpl implements UserService {
    private final UserMapper userMapper;
    private final LoginTokenService tokenService;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private static final String DUMMY_HASH =
            "$2a$10$04WY3rv3DMGQbqBGHA.SK.l4DizWrIR97P4Exc7kb399E9Lgy7LJG";

    public UserServiceImpl(UserMapper userMapper, LoginTokenService tokenService) {
        this.userMapper = userMapper;
        this.tokenService = tokenService;
    }

    @Override
    public LoginResult login(LoginDto loginDto) {
        if (loginDto.getPassword().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new LoginException(ResultStatusOrder.LOGIN_FAILED);
        }
        MiaoshaUser user = userMapper.getUserByMobile(loginDto.getMobile());
        // BCrypt 会从数据库哈希中读取盐，不能重新生成哈希后比较字符串。
        boolean matches = passwordEncoder.matches(loginDto.getPassword(),
                user == null ? DUMMY_HASH : user.getPasswordHash());
        if (user == null || !matches) {
            throw new LoginException(ResultStatusOrder.LOGIN_FAILED);
        }
        if (!UserStatus.ENABLED.matches(user.getStatus())) {
            throw new LoginException(ResultStatusOrder.ACCOUNT_DISABLED);
        }
        return new LoginResult(UserVo.from(user), tokenService.issueToken(user.getId()));
    }

    @Override
    public UserVo getCurrentUser(String token) {
        Long userId = tokenService.getUserId(token);
        if (userId == null || userId <= 0) {
            throw new LoginException(ResultStatusOrder.LOGIN_EXPIRED);
        }
        // 资料查询接口按需读库；秒杀热路径可直接复用 tokenService.getUserId。
        MiaoshaUser user = userMapper.getUserById(userId);
        if (user == null || !UserStatus.ENABLED.matches(user.getStatus())) {
            tokenService.revoke(token);
            throw new LoginException(ResultStatusOrder.LOGIN_EXPIRED);
        }
        return UserVo.from(user);
    }
}
