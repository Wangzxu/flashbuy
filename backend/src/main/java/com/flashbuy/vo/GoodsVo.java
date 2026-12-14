package com.flashbuy.vo;

import com.flashbuy.entity.Goods;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * @author w'z'x
 * @version 1.0
 * @description: 商品VO
 * @date 2026/12/12 21:39
 */
@Data
public class GoodsVo extends Goods {

    private BigDecimal miaoshaPrice;
    private Integer stockCount;
    private LocalDateTime startDate;
    private LocalDateTime endDate;
}
