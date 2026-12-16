package com.flashbuy.mapper;

import com.flashbuy.entity.MiaoshaOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 秒杀购买记录持久化。
 *
 * @author Wangzxu
 */
@Mapper
public interface MiaoshaOrderMapper {

    /** 未购买时返回 null；并发限购最终由数据库唯一约束保证。 */
    MiaoshaOrder selectMiaoshaOrder(@Param("userId") Long userId,
                                  @Param("goodsId") Long goodsId);

    /** 仅在重复键异常后、同一下单事务内调用；使用当前读确认并发购买记录。 */
    MiaoshaOrder selectMiaoshaOrderForUpdate(@Param("userId") Long userId,
                                           @Param("goodsId") Long goodsId);

    /** 返回插入行数，生成的主键回填到 order.id；唯一约束冲突向上抛出。 */
    int insertMiaoshaOrder(MiaoshaOrder order);

    List<MiaoshaOrder> selectMiaoshaOrderByGoodsId(Long goodsId);
}
