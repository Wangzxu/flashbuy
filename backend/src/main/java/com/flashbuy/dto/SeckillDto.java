package com.flashbuy.dto;

import lombok.Getter;
import lombok.Setter;

import javax.validation.constraints.NotNull;
import javax.validation.constraints.Positive;

/**
 * 秒杀下单请求；用户、成交价格、数量和状态由服务端确定。
 *
 * @author Wangzxu
 */
@Getter
@Setter
public class SeckillDto {

    @NotNull(message = "商品ID不能为空")
    @Positive(message = "商品ID必须大于0")
    private Long goodsId;
}
