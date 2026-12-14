package com.flashbuy.mapper;

import com.flashbuy.entity.OrderInfo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 订单持久化。
 *
 * @author Wangzxu
 */
@Mapper
public interface OrderMapper {

    /** 返回插入行数，生成的订单主键回填到 order.id。 */
    int insertOrder(OrderInfo order);
}
