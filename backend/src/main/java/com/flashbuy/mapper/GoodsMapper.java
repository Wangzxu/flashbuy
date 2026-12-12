package com.flashbuy.mapper;

import com.flashbuy.vo.GoodsVo;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface GoodsMapper {

    public GoodsVo selectGoodsById(Integer goodsId);

    public List<GoodsVo> selectGoodsList();

}
