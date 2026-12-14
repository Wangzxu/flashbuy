package com.flashbuy.mapper;

import com.flashbuy.vo.GoodsVo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface GoodsMapper {

    GoodsVo selectGoodsById(@Param("goodsId") Long goodsId);

    List<GoodsVo> selectGoodsList();

    /** 扣减一件秒杀库存；返回1表示成功，0表示商品无秒杀记录或已售罄。 */
    int reduceStock(@Param("goodsId") Long goodsId);

}
