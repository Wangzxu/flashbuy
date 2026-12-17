package com.flashbuy.mapper;

import com.flashbuy.entity.SeckillStockSyncTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface SeckillStockSyncTaskMapper {
    /** 与订单在同一事务插入，插入失败必须使订单回滚。 */
    int insertConfirmTask(SeckillStockSyncTask task);

    /** 重复请求不覆盖已有动作或归属，调用方随后校验原记录。 */
    int insertReleaseTaskIfAbsent(SeckillStockSyncTask task);

    SeckillStockSyncTask selectForUpdate(@Param("requestId") String requestId);

    List<String> selectDueRequestIds(@Param("now") LocalDateTime now, @Param("limit") int limit);

    int markDone(@Param("requestId") String requestId);

    int recordFailure(@Param("requestId") String requestId, @Param("status") int status,
                      @Param("nextAttemptAt") LocalDateTime nextAttemptAt,
                      @Param("lastError") String lastError);
}
