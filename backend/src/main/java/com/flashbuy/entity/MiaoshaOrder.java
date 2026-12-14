package com.flashbuy.entity;

import lombok.Getter;
import lombok.Setter;

/**
 * miaosha_order 表对应的秒杀购买记录。
 * 当前每件商品只参加一场秒杀，数据库通过用户和商品的唯一约束限制重复购买。
 *
 * @author Wangzxu
 */
@Getter
@Setter
public class MiaoshaOrder {

    private Long id;
    private Long userId;
    private Long goodsId;
    private Long orderId;
}
