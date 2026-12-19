package com.flashbuy.vo;

import com.flashbuy.common.SeckillRequestStatus;
import lombok.Getter;
import lombok.Setter;

/** 异步受理响应；状态序列化为枚举名称，受理成功不等于订单创建成功。 */
@Getter
@Setter
public class SeckillSubmitVo {

    private String requestId;
    private SeckillRequestStatus status;
}
