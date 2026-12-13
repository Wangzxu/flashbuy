package com.flashbuy.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Pattern;
import javax.validation.constraints.Size;

/**
 * 登录请求参数；账号状态由服务端从数据库读取。
 *
 * @author Wangzxu
 */
@Getter
@Setter
@ToString(exclude = "password")
public class LoginDto {

    @NotBlank(message = "手机号不能为空")
    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
    private String mobile;

    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 64, message = "密码长度必须在6到64个字符之间")
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String password;
}
