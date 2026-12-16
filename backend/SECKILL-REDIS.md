# Redis预热与预扣组件

当前阶段提供可独立测试的库存组件，原 `POST /miaosha/do_miaosha` 继续使用数据库事务下单。
预扣还没有接入HTTP主流程，后续需要完成数据库提交确认、幂等释放、结果不明时核对和取消库存同步。

## 使用顺序

只在暂停该商品下单和取消的准备阶段，或隔离测试环境中预热：

```java
warmupService.warmup(goodsId);

String requestId = UUID.randomUUID().toString().replace("-", "");
SeckillReserveStatus result = stockService.reserve(userId, goodsId, requestId);
```

`reserve` 的参数顺序为用户ID、商品ID、本次请求ID。它使用服务端毫秒时间，
通过 `StringRedisTemplate.execute()` 将三个Key和三个ARGV传给Lua。

## Key与状态

三个Key为 `flashbuy:seckill:{商品ID}:stock`、`activity` 和 `reservations`。
预热将当前数据库库存、北京时间转换后的活动时间、所有历史购买资格准备好，最后发布 `ready=1`。
历史购买资格包含已关闭订单；零库存可以预热；开始时间必须严格早于结束时间。
初始化脚本拒绝覆盖任何已经存在的相关Key；中途失败保留未就绪状态，等待受控核对处理。

资格Hash中的字段：`_init=1`、`user:用户ID=请求ID`、`owner:请求ID=用户ID`、
`state:请求ID=PENDING`、`created:请求ID=服务端毫秒时间`。
历史购买用户的 `user:用户ID` 值为 `history:订单ID`。

| 结果 | 值 | 含义 |
| --- | ---: | --- |
| SUCCESS | 0 | 新预扣成功，库存减一 |
| NOT_READY | 1 | 缓存缺失、类型/库存/时间数据异常或未初始化完成 |
| NOT_STARTED | 2 | 活动未开始 |
| ENDED | 3 | 活动结束，结束时刻也拒绝新预扣 |
| SOLD_OUT | 4 | 库存为零 |
| USER_ALREADY_RESERVED | 5 | 用户已有资格，包括历史购买记录 |
| REQUEST_ALREADY_RESERVED | 6 | 同用户同requestId的预扣已存在，库存不重复扣减 |
| REQUEST_FINISHED | 7 | 请求已结束或属于其他用户，需查询已有结果 |
| INVALID_ARGUMENT | 8 | Lua收到不合法参数 |

只有SUCCESS代表新的预扣。6、7不能直接作为新请求再次创建订单。
Redis调用超时可能发生在脚本已经执行之后，保留原requestId核对，不能随意更换ID重试或直接加回库存。
这些是内部结果值，HTTP层错误映射留待接入阶段实现。

脚本兼容本机Redis 3.2.100，使用HMSET，所有预期的数据校验都放在写操作之前。
当前不为活动Key自动设置TTL，不在流量运行中自动重建或覆盖库存。

## 真实Redis集成测试

`SeckillStockRedisIntegrationTest` 使用真实Redis、真实MyBatis和隔离H2数据库，
检查预热、零库存、历史限购、20并发抢5件、同用户并发、同请求重试、时间边界及异常缓存。
测试必须使用独立临时Redis，通过环境变量指定端口：

```powershell
$env:FLASHBUY_REDIS_TEST_PORT = '临时Redis端口'
mvn test -Dtest=SeckillStockRedisIntegrationTest
Remove-Item Env:FLASHBUY_REDIS_TEST_PORT
```

未设置变量时该集成测试跳过。测试只清理固定测试商品3000000000的三个Key，
不要把该端口指向业务Redis。测试不会写本机MySQL数据库，也不会创建真实订单。
