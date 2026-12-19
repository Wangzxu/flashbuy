package com.flashbuy.dto;

import lombok.Getter;
import lombok.Setter;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Pattern;
import javax.validation.constraints.Positive;

/**
 * 异步秒杀提交参数。
 * 一次购买尝试由前端生成 requestId，网络重试沿用该 ID；新的购买尝试使用新的 ID。
 * 用户 ID 从登录态取得，价格、数量和状态由服务端确定。
 *
 * @author Wangzxu
 */
@Getter
@Setter
public class SeckillSubmitDto {

    @NotNull(message = "商品ID不能为空")
    @Positive(message = "商品ID必须大于0")
    private Long goodsId;

    @NotBlank(message = "请求ID不能为空")
    @Pattern(regexp = "[0-9a-f]{32}", message = "请求ID必须为32位小写十六进制字符")
    private String requestId;
}
