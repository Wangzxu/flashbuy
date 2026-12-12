package com.flashbuy.service;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.vo.GoodsVo;

import java.util.List;

public interface GoodsService {

    /*
    获取单个商品
     */
    public ApiResponse<GoodsVo> getGoodById(Integer goodsId);

    /*
    获取全部商品
     */
    public ApiResponse<List<GoodsVo>> listGoods();
}
