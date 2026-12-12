package com.flashbuy.controller;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.service.GoodsService;
import com.flashbuy.vo.GoodsVo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * @author w'z'x
 * @version 1.0
 * @description: 商品接口类
 * @date 2026/12/12 21:11
 */
@RestController
@RequestMapping("/goods")
public class GoodsController {
    @Autowired
    GoodsService goodsService;

    @GetMapping("/detail/{id}")
    public ApiResponse<GoodsVo> getGoodsDetail(@PathVariable Integer id) {
        return goodsService.getGoodById(id);
    }

    @GetMapping("/list")
    public ApiResponse<List<GoodsVo>> getGoodsList() {
        return goodsService.listGoods();
    }

}
