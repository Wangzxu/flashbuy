package com.flashbuy.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import javax.validation.constraints.AssertTrue;
import javax.validation.constraints.Max;
import javax.validation.constraints.Min;

/** 发送重试参数；连接地址、账号等使用 spring.rabbitmq 配置。 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "flashbuy.mq")
public class SeckillMqProperties {
    private boolean enabled = true;
    private boolean publisherJobEnabled = true;
    @Min(100) private long intervalMs = 5000;
    @Min(0) private long initialDelayMs = 10000;
    @Min(1) @Max(500) private int batchSize = 50;
    @Min(1) @Max(300) private int leaseSeconds = 30;
    @Min(100) @Max(60000) private long confirmTimeoutMs = 5000;
    @Min(1) @Max(1000) private int maxAttempts = 10;

    @AssertTrue(message = "发送租约必须长于确认超时")
    public boolean isLeaseLongerThanConfirmTimeout() {
        return leaseSeconds * 1000L > confirmTimeoutMs;
    }
}
