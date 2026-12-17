package com.flashbuy.common;

import java.time.LocalDateTime;
import java.time.ZoneId;

/** 库存同步任务统一退避策略，扫描时间可能晚于计划时间。 @author Wangzxu */
public final class RetryBackoff {
    private RetryBackoff() {
    }

    public static LocalDateTime nextAttemptAt(int previousAttempts) {
        long seconds = Math.min(300, 5L << Math.min(Math.max(previousAttempts, 0), 6));
        return LocalDateTime.now(ZoneId.of("Asia/Shanghai")).plusSeconds(seconds);
    }
}
