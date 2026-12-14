package com.flashbuy.controller;

import com.flashbuy.common.ApiResponse;
import com.flashbuy.dto.SeckillDto;
import com.flashbuy.service.MiaoshaService;
import com.flashbuy.vo.SeckillOrderVo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.validation.Valid;

/**
 * @author w'z'x
 * @version 1.0
 * @description: 秒杀
 * @date 2026/12/14 20:34
 */
@RestController
@RequestMapping("/miaosha")
public class MiaoshaController {
    @Autowired
    private MiaoshaService miaoshaService;

    @PostMapping("/do_miaosha")
    public ApiResponse<SeckillOrderVo> doMiaosha(
            @RequestAttribute("loginUserId") Long userId,
            @Valid @RequestBody SeckillDto dto) {
        SeckillOrderVo result = miaoshaService.seckill(userId, dto.getGoodsId());
        return ApiResponse.success(result);
    }

}
