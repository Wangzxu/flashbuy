package com.flashbuy.entity;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 已知事务结果对应的Redis确认/释放任务；UNKNOWN结果不能创建RELEASE任务。 */
@Getter
@Setter
public class SeckillStockSyncTask {
    public static final String CONFIRM = "CONFIRM";
    public static final String RELEASE = "RELEASE";
    public static final int PENDING = 0;
    public static final int DONE = 1;
    public static final int BLOCKED = 2;

    private String requestId;
    private Long userId;
    private Long goodsId;
    private String action;
    private Long orderId;
    private Integer status;
    private Integer attempts;
    private LocalDateTime nextAttemptAt;
    private String lastError;
}
