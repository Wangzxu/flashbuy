package com.flashbuy.service.impl;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.mapper.GoodsMapper;
import com.flashbuy.service.GoodsService;
import com.flashbuy.vo.GoodsVo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * @author w'z'x
 * @version 1.0
 * @description: TODO
 * @date 2026/12/12 21:25
 */
@Service
public class GoodsServiceImpl implements GoodsService {
    @Autowired
    private GoodsMapper goodsMapper;

    private static Logger logger = LoggerFactory.getLogger(GoodsServiceImpl.class);

    @Override
    public ApiResponse<GoodsVo> getGoodById(Integer id) {
        try {
            if(id < 0) return ApiResponse.fail(ResultStatusOrder.ORDER_NOT_EXIST);
            GoodsVo goodsVo = goodsMapper.selectGoodsById(id);
            if(goodsVo == null){
                return ApiResponse.fail(ResultStatusOrder.ORDER_NOT_EXIST);
            }
            return ApiResponse.success(goodsVo);
        }catch (Exception e){
            logger.error("{}：获取单个商品失败", e.getMessage());
            return ApiResponse.fail(ResultStatusOrder.ORDER_GET_FAIL);
        }
    }

    @Override
    public ApiResponse<List<GoodsVo>> listGoods() {
        try {
            List<GoodsVo> goodsVos = goodsMapper.selectGoodsList();
            return ApiResponse.success(goodsVos);
        }catch (Exception e){
            logger.error("{}：获取多个商品信息失败", e.getMessage());
            return ApiResponse.fail(ResultStatusOrder.ORDER_GET_FAIL);
        }
    }

}
