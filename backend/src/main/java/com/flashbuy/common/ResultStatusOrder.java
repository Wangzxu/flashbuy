package com.flashbuy.common;

/**
 * 普通返回类
 * 1打头 系统系列错误
 * 2 注册登录系列错误
 * 3 check 系列错误
 * 4 秒杀错误
 * 5 商品错误
 * 6 订单错误
 *
 * @author qiurunze
 */
public enum ResultStatusOrder {
    SUCCESS(0, "成功"),
    FAILD(-1, "失败"),
    EXCEPTION(-1, "系统异常"),
    PARAM_ERROR(10000, "参数错误"),
    SYSTEM_ERROR(10001, "系统错误"),
    FILE_NOT_EXIST(10002, "文件不存在"),
    FILE_NOT_DOWNLOAD(10003, "文件没有下载"),
    FILE_NOT_GENERATE(10004, "文件没有生成"),
    FILE_NOT_STORAGE(10005, "文件没有入库"),
    SYSTEM_DB_ERROR(10006, "数据库系统错误"),
    FILE_ALREADY_DOWNLOAD(10007, "文件已经下载"),
    DATA_ALREADY_PEXISTS(10008, "数据已经存在"),
    SERVICE_UNAVAILABLE(10009, "服务暂不可用，请稍后重试"),


    /**
     * 注册登录
     */
    RESIGETR_SUCCESS(20000, "注册成功!"),
    RESIGETER_FAIL(200001, "注册失败!"),
    CODE_FAIL(200002, "验证码不一致!"),
    LOGIN_FAILED(20001, "手机号或密码错误"),
    ACCOUNT_DISABLED(20002, "账号已禁用"),
    LOGIN_EXPIRED(40102, "登录已过期，请重新登录"),

    /**
     * check
     */
    BIND_ERROR(30001, "参数校验异常：%s"),
    ACCESS_LIMIT_REACHED(30002, "请求非法!"),
    REQUEST_ILLEGAL(30004, "访问太频繁!"),
    SESSION_ERROR(30005, "Session不存在或者已经失效!"),
    PASSWORD_EMPTY(30006, "登录密码不能为空!"),
    MOBILE_EMPTY(30007, "手机号不能为空!"),
    MOBILE_ERROR(30008, "手机号格式错误!"),
    MOBILE_NOT_EXIST(30009, "账号不存在!"),
    PASSWORD_ERROR(30010, "密码错误!"),
    USER_NOT_EXIST(30011, "用户不存在！"),

    /**
     * 订单模块
     */
    ORDER_NOT_EXIST(60001, "订单不存在"),
    ORDER_CANNOT_CANCEL(60002, "订单无法取消"),

    /**
     * 秒杀模块
     */
    MIAO_SHA_OVER(40001, "商品已经秒杀完毕"),
    REPEATE_MIAOSHA(40002, "不能重复秒杀"),
    MIAOSHA_FAIL(40003, "秒杀失败"),
    ORDER_GET_FAIL(40004, "订单获取失败"),

    // 保留上面的历史错误码，新下单流程使用以下明确区分的业务状态。
    SECKILL_GOODS_NOT_FOUND(40005, "秒杀商品不存在"),
    SECKILL_NOT_STARTED(40006, "秒杀尚未开始"),
    SECKILL_ENDED(40007, "秒杀已经结束"),
    STOCK_NOT_ENOUGH(40008, "商品已售罄"),
    REPEAT_SECKILL(40009, "请勿重复秒杀"),

    /** 商品模块，与秒杀活动状态分别定义。 */
    GOODS_NOT_EXIST(50001, "商品不存在"),
    GOODS_GET_FAIL(50002, "商品查询失败");

    /** 枚举实例全局共享，错误码和提示保持不可变。 */
    private final int code;
    private final String message;

    private ResultStatusOrder(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int getCode() {
        return this.code;
    }

    public String getMessage() {
        return this.message;
    }

    public String getName() {
        return this.name();
    }

    public String getOutputName() {
        return this.name();
    }

    public String toString() {
        return this.getName();
    }
}
