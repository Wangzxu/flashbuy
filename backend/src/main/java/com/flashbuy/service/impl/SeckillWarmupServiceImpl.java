package com.flashbuy.service.impl;

import com.flashbuy.common.RedisKeys;
import com.flashbuy.common.ResultStatusOrder;
import com.flashbuy.entity.MiaoshaOrder;
import com.flashbuy.entity.OrderInfo;
import com.flashbuy.exception.SeckillException;
import com.flashbuy.mapper.GoodsMapper;
import com.flashbuy.mapper.MiaoshaOrderMapper;
import com.flashbuy.mapper.OrderMapper;
import com.flashbuy.service.SeckillWarmupService;
import com.flashbuy.vo.GoodsVo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @author w'z'x
 * @version 1.0
 * @description: TODO
 * @date 2026/12/16 13:15
 */
@Service
public class SeckillWarmupServiceImpl implements SeckillWarmupService {

    private final GoodsMapper goodsMapper;
    private final MiaoshaOrderMapper miaoshaOrderMapper;
    private final OrderMapper orderMapper;
    private final StringRedisTemplate redisTemplate;

    private final DefaultRedisScript<Long> claimScript;

    public SeckillWarmupServiceImpl(
            GoodsMapper goodsMapper,
            MiaoshaOrderMapper miaoshaOrderMapper,
            OrderMapper orderMapper,
            StringRedisTemplate redisTemplate) {

        this.goodsMapper = goodsMapper;
        this.miaoshaOrderMapper = miaoshaOrderMapper;
        this.orderMapper = orderMapper;
        this.redisTemplate = redisTemplate;

        // 加载脚本文件，声明脚本返回Long
        this.claimScript = new DefaultRedisScript<>();
        this.claimScript.setLocation(
                new ClassPathResource(
                        "lua/seckill-warmup-claim.lua"));
        this.claimScript.setResultType(Long.class);
    }

    @Override
    public void warmup(Long goodsId) {
        // 获取商品信息
        GoodsVo goodsVo = goodsMapper.selectGoodsById(goodsId);
        if (goodsVo == null) {
            throw new SeckillException(ResultStatusOrder.SECKILL_GOODS_NOT_FOUND);
        }
        if(goodsVo.getStockCount() == null
                || goodsVo.getStockCount() < 0
                || goodsVo.getStartDate() == null
                || goodsVo.getEndDate() == null
                || !goodsVo.getStartDate().isBefore(goodsVo.getEndDate())) {
            throw new SeckillException(ResultStatusOrder.PARAM_ERROR);
        }

        // 获取键名
        String activityKey = RedisKeys.seckillActivity(goodsId);
        String stockKey = RedisKeys.seckillStock(goodsId);
        String reservationKey = RedisKeys.seckillReservations(goodsId);

        // 获取时区
        ZoneId zoneId = ZoneId.of("Asia/Shanghai");
        Long startDta = goodsVo.getStartDate().atZone(zoneId).toInstant().toEpochMilli();
        Long endDate = goodsVo.getEndDate().atZone(zoneId).toInstant().toEpochMilli();

        // 获取秒杀过的订单名称
        List<MiaoshaOrder> miaoshaOrders =
                miaoshaOrderMapper.selectMiaoshaOrderByGoodsId(goodsId);
        // 预热须暂停并排空下单和取消；这些订单的库存已在MySQL快照内加回。
        List<OrderInfo> closedOrders = orderMapper.selectClosedOrdersByGoodsId(goodsId);

        // 执行脚本获取预热权限
        Long confirm = redisTemplate.execute(claimScript, Arrays.asList(stockKey, activityKey, reservationKey,
                RedisKeys.seckillPublishDue(goodsId)));
        if (confirm == null || confirm != 1L) {
            throw new IllegalStateException("初始化资格未取得，请核对现有缓存；禁止覆盖");
        }

        // 写入stock
        redisTemplate.opsForValue().set(stockKey,goodsVo.getStockCount().toString());

        // redis输入hash
        HashOperations<String, String, String> hashes = redisTemplate.opsForHash();

        // redis写入activity
        Map<String, String> activity = new HashMap<>();
        activity.put("startAt", startDta.toString());
        activity.put("endAt", endDate.toString());
        hashes.putAll(activityKey,activity);

        // 写入购买记录
        Map<String, String> batch = new HashMap<>();

        for (MiaoshaOrder order : miaoshaOrders) {
            batch.put(
                    "user:" + order.getUserId(),
                    "history:" + order.getOrderId());

            if (batch.size() >= 1000) {
                hashes.putAll(reservationKey, batch);
                batch.clear();
            }
        }

        if (!batch.isEmpty()) {
            hashes.putAll(reservationKey, batch);
        }

        batch.clear();
        for (OrderInfo order : closedOrders) {
            batch.put("cancelled:" + order.getId(), order.getUserId() + ":" + order.getGoodsCount());
            // 保留取消订单的限购资格，兼容旧订单。
            batch.put("user:" + order.getUserId(), "history:" + order.getId());
            if (batch.size() >= 1000) {
                hashes.putAll(reservationKey, batch);
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            hashes.putAll(reservationKey, batch);
        }

        // 即使没有历史购买记录，也创建初始化标记
        hashes.put(reservationKey, "_init", "1");

        // 6. 最后发布“准备完成”
        hashes.put(activityKey, "ready", "1");

    }
}
