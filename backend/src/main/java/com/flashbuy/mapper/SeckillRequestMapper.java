package com.flashbuy.mapper;

import com.flashbuy.entity.SeckillRequest;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

@Mapper
public interface SeckillRequestMapper {

    /** 仅插入 PROCESSING 请求；必须与 outbox 插入处于同一个事务，重复 ID 不覆盖。 */
    int insertProcessing(SeckillRequest request);

    /** 供结果查询使用，用户 ID 从登录态取得。 */
    SeckillRequest selectByRequestIdAndUserId(@Param("requestId") String requestId,
                                            @Param("userId") Long userId);

    /** 仅内部消费/核对使用；须在事务内调用并核对 userId、goodsId。 */
    SeckillRequest selectForUpdate(@Param("requestId") String requestId);

    /** 与订单及 CONFIRM 任务同事务；仅绑定属于该请求的订单。 */
    int markSuccess(@Param("requestId") String requestId, @Param("userId") Long userId,
                    @Param("goodsId") Long goodsId, @Param("orderId") Long orderId,
                    @Param("now") LocalDateTime now);

    /** 仅确定业务失败时调用，与 RELEASE 任务同事务；不能据此推断未知事务已回滚。 */
    int markFailed(@Param("requestId") String requestId, @Param("userId") Long userId,
                   @Param("goodsId") Long goodsId, @Param("failureCode") Integer failureCode,
                   @Param("lastError") String lastError, @Param("now") LocalDateTime now);

    /** 数据冲突进入待核对状态；不会覆盖已有成功或失败结果。 */
    int markReviewRequired(@Param("requestId") String requestId, @Param("userId") Long userId,
                           @Param("goodsId") Long goodsId, @Param("lastError") String lastError,
                           @Param("now") LocalDateTime now);
}
