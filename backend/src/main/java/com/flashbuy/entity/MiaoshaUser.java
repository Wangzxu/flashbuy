package com.flashbuy.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * miaosha_user 表对应的用户实体。
 *
 * @author Wangzxu
 */
@Getter
@Setter
@ToString(exclude = "passwordHash")
public class MiaoshaUser {

    private Long id;
    private String mobile;

    @JsonIgnore
    private String passwordHash;

    private String nickname;

    /**
     * 0：禁用，1：正常。不要由登录请求传入。
     */
    private Integer status;

    private LocalDateTime createTime;
}
