package com.flashbuy.mapper;

import com.flashbuy.entity.OrderInfo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 订单持久化。
 *
 * @author Wangzxu
 */
@Mapper
public interface OrderMapper {

    /** 返回插入行数，生成的订单主键回填到 order.id。 */
    int insertOrder(OrderInfo order);

    /**
     * 按预扣请求ID查询订单，不存在返回null；供后端核对提交结果使用。
     * 若用于向用户返回结果，Service还必须核对订单的userId和goodsId。
     * 查询不到不代表事务已经回滚，不可据此直接释放Redis库存。
     */
    OrderInfo selectOrderByRequestId(@Param("requestId") String requestId);

    /** 受控预热时读取已关闭订单，标记其库存已包含在数据库快照中。 */
    List<OrderInfo> selectClosedOrdersByGoodsId(@Param("goodsId") Long goodsId);

    /** 只查询当前用户自己的订单；不存在或属于其他用户时返回 null。 */
    OrderInfo selectOrderByIdAndUserId(@Param("orderId") Long orderId,
                                     @Param("userId") Long userId);

    /** 锁定查询自己的订单；必须在 Service 事务中调用，锁持有到事务结束。 */
    OrderInfo selectOrderForUpdate(@Param("orderId") Long orderId,
                                  @Param("userId") Long userId);

    /** 将自己的待支付订单从0改为2；返回1才表示本次成功关闭，0表示未修改。 */
    int closeUnpaidOrder(@Param("orderId") Long orderId,
                         @Param("userId") Long userId);

    /** 统计当前用户全部状态的订单数量。 */
    long countOrdersByUserId(@Param("userId") Long userId);

    /**
     * 分页查询当前用户的订单；offset从0开始，size应由上层校验为1到50。
     * 按创建时间、订单ID倒序排列；无记录返回空列表。
     */
    List<OrderInfo> selectOrderPage(@Param("userId") Long userId,
                                   @Param("offset") long offset,
                                   @Param("size") int size);
}
