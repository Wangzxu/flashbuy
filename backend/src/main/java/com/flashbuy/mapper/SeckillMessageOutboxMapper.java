package com.flashbuy.mapper;

import com.flashbuy.entity.SeckillMessageOutbox;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface SeckillMessageOutboxMapper {

    /** 与请求同事务插入；payload 为固定 JSON，重复 ID 或 requestId 不覆盖。 */
    int insertPending(SeckillMessageOutbox message);

    SeckillMessageOutbox selectByMessageId(@Param("messageId") String messageId);

    SeckillMessageOutbox selectByRequestId(@Param("requestId") String requestId);

    /** 返回到期 PENDING 或租约已过期的 SENDING，查询本身不获得发送资格。 */
    List<String> selectDueMessageIds(@Param("now") LocalDateTime now, @Param("limit") int limit);

    /** 原子抢占并将 attempts 加一；返回 1 后，以 expectedAttempts+1 作为本轮回调版本。 */
    int claimForSend(@Param("messageId") String messageId, @Param("expectedAttempts") int expectedAttempts,
                     @Param("now") LocalDateTime now, @Param("leaseUntil") LocalDateTime leaseUntil);

    /** 仅当前发送轮次可确认；调用方须先处理 mandatory return，不能将未路由消息标为成功。 */
    int markConfirmed(@Param("messageId") String messageId, @Param("attempt") int attempt,
                      @Param("now") LocalDateTime now);

    /** 当前轮次失败或结果不明时退避重发，同一 messageId/requestId/payload 保持不变。 */
    int recordFailure(@Param("messageId") String messageId, @Param("attempt") int attempt,
                      @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
                      @Param("lastError") String lastError, @Param("now") LocalDateTime now);

    int markReviewRequired(@Param("messageId") String messageId, @Param("attempt") int attempt,
                           @Param("lastError") String lastError, @Param("now") LocalDateTime now);
}
