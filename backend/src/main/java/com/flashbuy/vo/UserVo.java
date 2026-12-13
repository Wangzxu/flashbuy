package com.flashbuy.vo;

import com.flashbuy.entity.MiaoshaUser;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.util.Objects;

/**
 * 返回给前端的用户信息，不包含密码或密码哈希。
 *
 * @author Wangzxu
 */
@Getter
@Setter
@ToString
public class UserVo {

    private Long id;
    private String mobile;
    private String nickname;
    private Integer status;

    public static UserVo from(MiaoshaUser user) {
        Objects.requireNonNull(user, "user must not be null");
        UserVo vo = new UserVo();
        vo.setId(user.getId());
        vo.setMobile(user.getMobile());
        vo.setNickname(user.getNickname());
        vo.setStatus(user.getStatus());
        return vo;
    }
}
