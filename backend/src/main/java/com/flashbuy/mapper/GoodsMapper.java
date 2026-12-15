package com.flashbuy.mapper;

import com.flashbuy.entity.Goods;
import com.flashbuy.vo.GoodsVo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface GoodsMapper {

    GoodsVo selectGoodsById(@Param("goodsId") Long goodsId);

    /** 查询基础商品，供订单详情获取图片；不依赖商品是否仍参加秒杀。 */
    Goods selectGoodsBaseById(@Param("goodsId") Long goodsId);

    List<GoodsVo> selectGoodsList();

    /** 扣减一件秒杀库存；返回1表示成功，0表示商品无秒杀记录或已售罄。 */
    int reduceStock(@Param("goodsId") Long goodsId);

    /**
     * 恢复秒杀库存，数量必须取自订单且大于0。
     * 仅在同一事务内成功关闭订单后调用；返回0表示商品无秒杀记录或数量非法。
     */
    int restoreStock(@Param("goodsId") Long goodsId,
                     @Param("goodsCount") Integer goodsCount);

}
