package com.flashbuy.mapper;

import com.flashbuy.entity.OrderCancelStockTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/** 取消库存任务按orderId唯一，必须在关闭订单的事务中插入。 @author Wangzxu */
@Mapper
public interface OrderCancelStockTaskMapper {
    int insertTask(OrderCancelStockTask task);

    OrderCancelStockTask selectForUpdate(@Param("orderId") Long orderId);

    List<Long> selectDueOrderIds(@Param("now") LocalDateTime now, @Param("limit") int limit);

    int markDone(@Param("orderId") Long orderId);

    int recordFailure(@Param("orderId") Long orderId, @Param("status") int status,
                      @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
                      @Param("lastError") String lastError);
}
