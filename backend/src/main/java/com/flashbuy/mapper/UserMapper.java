package com.flashbuy.mapper;

import com.flashbuy.entity.MiaoshaUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserMapper {

    MiaoshaUser getUserByMobile(@Param("mobile") String mobile);
    MiaoshaUser getUserById(@Param("id") Long id);
}
