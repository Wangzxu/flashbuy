package com.flashbuy.service;

import com.flashbuy.service.model.LoginResult;
import com.flashbuy.dto.LoginDto;
import com.flashbuy.vo.UserVo;

import javax.validation.Valid;

public interface UserService {

    LoginResult login(LoginDto loginDto);

    UserVo getCurrentUser(String token);
}
