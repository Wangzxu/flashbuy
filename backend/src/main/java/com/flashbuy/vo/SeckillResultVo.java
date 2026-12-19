package com.flashbuy.vo;

import com.flashbuy.common.SeckillRequestStatus;
import lombok.Getter;
import lombok.Setter;

/** 仅向请求所属用户返回；不含消息发送信息或内部 lastError。 */
@Getter
@Setter
public class SeckillResultVo {

    private String requestId;
    private SeckillRequestStatus status;

    /** 仅 SUCCESS 时填写；订单之后取消也不改变本请求曾成功下单的事实。 */
    private Long orderId;

    /** 仅 FAILED 时填写，对应 ResultStatusOrder 的业务错误码。 */
    private Integer failureCode;
}
