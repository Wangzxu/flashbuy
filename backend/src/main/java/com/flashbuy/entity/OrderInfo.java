package com.flashbuy.entity;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * order_info 表对应的订单实体；名称和价格保留下单时的快照。
 *
 * @author Wangzxu
 */
@Getter
@Setter
public class OrderInfo {

    private Long id;

    /** 对应Redis预扣的32位请求ID；历史订单及尚未接入预扣的订单可以为空。 */
    private String requestId;

    private Long userId;
    private Long goodsId;
    private String goodsName;
    private Integer goodsCount;

    /** 实际成交单价，秒杀订单取数据库中的秒杀价格。 */
    private BigDecimal goodsPrice;

    /** 订单状态，取值见 com.flashbuy.common.OrderStatus。 */
    private Integer status;

    private LocalDateTime createTime;
    private LocalDateTime payTime;
}
