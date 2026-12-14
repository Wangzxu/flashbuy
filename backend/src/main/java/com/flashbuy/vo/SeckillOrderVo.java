package com.flashbuy.vo;

import lombok.Getter;
import lombok.Setter;

/**
 * 同步秒杀下单成功后的响应，供前端跳转订单详情。
 *
 * @author Wangzxu
 */
@Getter
@Setter
public class SeckillOrderVo {

    private Long orderId;
}
