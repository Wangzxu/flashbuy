package com.flashbuy.entity;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 与取消订单事务一起落库的Redis库存同步任务。 @author Wangzxu */
@Getter
@Setter
public class OrderCancelStockTask {
    public static final int PENDING = 0;
    public static final int DONE = 1;
    public static final int BLOCKED = 2;

    private Long orderId;
    private Long userId;
    private Long goodsId;
    private Integer goodsCount;
    private Integer status;
    private Integer attempts;
    private LocalDateTime nextAttemptAt;
    private String lastError;
}
