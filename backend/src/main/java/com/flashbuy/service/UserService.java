package com.flashbuy.service;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.dto.LoginDto;
import com.flashbuy.vo.UserVo;

public interface UserService {

    public ApiResponse<UserVo> login(LoginDto loginDto);
}
