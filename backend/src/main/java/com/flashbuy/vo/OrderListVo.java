package com.flashbuy.vo;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单列表中的一条概要，所有信息来自订单快照。
 * 完整信息通过订单详情接口获取。
 *
 * @author Wangzxu
 */
@Getter
@Setter
public class OrderListVo {

    private Long orderId;
    private Long goodsId;
    private String goodsName;
    private Integer goodsCount;
    private BigDecimal goodsPrice;
    private Integer status;
    private LocalDateTime createTime;
}
