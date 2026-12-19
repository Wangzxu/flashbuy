package com.flashbuy.message;

import lombok.Getter;
import lombok.Setter;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Pattern;
import javax.validation.constraints.Positive;

/** 下单消息的 JSON 数据结构；消费者仍须核对请求表中的用户、商品和状态。 */
@Getter
@Setter
public class SeckillOrderMessage {

    @NotBlank(message = "消息ID不能为空")
    @Pattern(regexp = "[0-9a-f]{32}", message = "消息ID必须为32位小写十六进制字符")
    private String messageId;

    @NotBlank(message = "请求ID不能为空")
    @Pattern(regexp = "[0-9a-f]{32}", message = "请求ID必须为32位小写十六进制字符")
    private String requestId;

    @NotNull(message = "用户ID不能为空")
    @Positive(message = "用户ID必须大于0")
    private Long userId;

    @NotNull(message = "商品ID不能为空")
    @Positive(message = "商品ID必须大于0")
    private Long goodsId;
}
