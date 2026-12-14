package com.flashbuy.vo;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单详情响应；名称、价格取订单快照，图片取商品信息。
 * 查询前必须校验订单属于当前登录用户。
 *
 * @author Wangzxu
 */
@Getter
@Setter
public class OrderDetailVo {

    private Long orderId;
    private Long goodsId;
    private String goodsName;
    private String goodsImg;
    private Integer goodsCount;
    private BigDecimal goodsPrice;
    private Integer status;
    private LocalDateTime createTime;
    private LocalDateTime payTime;
}
