package com.flashbuy.dto;

import lombok.Getter;
import lombok.Setter;

import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotNull;

/**
 * 订单列表查询参数，用 @Valid @ModelAttribute 接收GET查询参数。
 * 用户ID从登录请求属性获取，不接受前端指定用户。
 *
 * @author Wangzxu
 */
@Getter
@Setter
public class OrderListDto {

    @NotNull(message = "页码不能为空")
    @Min(value = 1, message = "页码必须大于等于1")
    private Integer page = 1;

    @NotNull(message = "每页条数不能为空")
    @Min(value = 1, message = "每页条数必须大于等于1")
    @Max(value = 50, message = "每页条数不能超过50")
    private Integer size = 10;
}
