package com.flashbuy.service.impl;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.common.UserStatus;
import com.flashbuy.dto.LoginDto;
import com.flashbuy.entity.MiaoshaUser;
import com.flashbuy.mapper.UserMapper;
import com.flashbuy.service.UserService;
import com.flashbuy.vo.UserVo;
import org.springframework.beans.factory.annotation.Autowired;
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
    @Autowired
    private UserMapper userMapper;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Override
    public ApiResponse<UserVo> login(LoginDto loginDto) {
        MiaoshaUser user = userMapper.getUserByMobile(loginDto.getMobile());
        // BCrypt 会从数据库哈希中读取盐，不能重新生成哈希后比较字符串。
        if (user == null || !passwordEncoder.matches(loginDto.getPassword(), user.getPasswordHash())) {
            return ApiResponse.fail(ResultStatusOrder.LOGIN_FAILED);
        }
        if (!UserStatus.ENABLED.matches(user.getStatus())) {
            return ApiResponse.fail(ResultStatusOrder.ACCOUNT_DISABLED);
        }
        return ApiResponse.success(UserVo.from(user));
    }
}
