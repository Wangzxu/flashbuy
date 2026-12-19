package com.flashbuy.entity;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 与请求同事务保存的固定消息；数据库状态码见 OutboxStatus。 */
@Getter
@Setter
public class SeckillMessageOutbox {

    private String messageId;
    private String requestId;

    /** SeckillOrderMessage 的 JSON 快照，重发时保持不变。 */
    private String payload;
    private Integer status;

    /** 每次抢占发送时加一，同时作为发送回调的版本号。 */
    private Integer attempts;

    /** PENDING 时为重试时间，SENDING 时为本轮发送租约到期时间。 */
    private LocalDateTime nextAttemptAt;
    private String lastError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
