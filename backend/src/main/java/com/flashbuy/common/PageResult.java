package com.flashbuy.common;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

/**
 * 分页响应。records为当前页记录，total为符合条件的总记录数。
 * 无订单或页码超出范围时，records使用空列表。
 *
 * @author Wangzxu
 */
@Getter
@AllArgsConstructor
public class PageResult<T> {

    private final List<T> records;
    private final long total;
    private final int page;
    private final int size;
}
