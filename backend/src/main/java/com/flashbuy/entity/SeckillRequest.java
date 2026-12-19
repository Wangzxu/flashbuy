package com.flashbuy.entity;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 一次预扣成功后被受理的购买请求；数据库状态码见 SeckillRequestStatus。 */
@Getter
@Setter
public class SeckillRequest {

    private String requestId;
    private Long userId;
    private Long goodsId;
    private Integer status;

    /** 可信的成功预扣时间（北京时间），不能使用消费时间或前端传来的时间替代。 */
    private LocalDateTime reservedAt;
    private Long orderId;
    private Integer failureCode;

    /** 内部排查信息，不直接暴露给前端。 */
    private String lastError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
