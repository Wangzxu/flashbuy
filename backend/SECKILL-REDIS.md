# Redis预热、预扣与状态确认组件

`POST /miaosha/do_miaosha` 已由`SeckillOrderService`编排Redis预扣、MySQL事务下单和提交确认。
取消订单已接入持久任务、Redis库存恢复和定时重试。
confirm/release已接入数据库持久任务和指数退避重试。下单预扣或数据库提交结果不明时的自动核对仍待实现。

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
这些是内部结果值，HTTP层由SeckillOrderService映射为业务异常；未就绪和已有请求待核对返回服务暂不可用。

脚本兼容本机Redis 3.2.100，使用HMSET，所有预期的数据校验都放在写操作之前。
当前不为活动Key自动设置TTL，不在流量运行中自动重建或覆盖库存。

## 确认和释放如何配合

Java负责按顺序调用各个Lua，Lua之间不互相调用。它们共享相同的三个Key以及userId、requestId：

```text
warmup（暂停该商品下单和取消期间执行一次）
  → reserve：库存减一，记录PENDING
      → 数据库事务确定提交 → confirm：CONFIRMED，记录order_info.id
      → 数据库事务确定回滚 → release：库存加一，删除本请求的用户资格，记录RELEASED
```

Java调用签名：

```java
stockService.confirm(userId, goodsId, requestId, orderId);
stockService.release(userId, goodsId, requestId);
```

`confirm`仅更新请求状态和`order:请求ID=订单ID`，不改变库存，也不释放限购资格。
重复确认同一订单返回ALREADY_APPLIED；换订单号、释放已确认请求均返回STATE_CONFLICT。
ID在Lua中按字符串比较，避免BIGINT精度损失。

`release`只允许PENDING变成RELEASED，库存只加一次。
保留owner、state、created作为请求历史，删除匹配的`user:用户ID`资格，允许用户用新requestId重试。
旧请求重复释放返回ALREADY_APPLIED，不会删除该用户后来取得的新资格。
已释放请求不能重新确认或重新预扣。活动结束后仍允许完成已有预扣的确认或释放。

两个方法使用独立的内部返回值`SeckillStockMutationStatus`：

| 结果 | 值 | 含义 |
| --- | ---: | --- |
| SUCCESS | 0 | 本次完成了确认或释放 |
| ALREADY_APPLIED | 1 | 相同操作已完成，重复调用未修改数据 |
| NOT_READY | 2 | 缓存缺失、类型错误、未就绪或请求记录不完整；释放还会检查库存格式和上限 |
| NOT_FOUND | 3 | 本请求不存在，不自动创建请求或补库存 |
| OWNER_MISMATCH | 4 | 请求属于其他用户 |
| STATE_CONFLICT | 5 | 请求终态与本次操作冲突，或确认订单号不同 |
| INVALID_ARGUMENT | 6 | Lua参数不合法；Java也会提前校验 |

只有SUCCESS、ALREADY_APPLIED表示该操作已完成。其他结果应保留原请求并核对，不能忽略。
Lua只保证Redis内的状态互斥，不验证MySQL是否提交；必须由Java调用方保证调用时机。
Spring事务方法需要通过代理调用，并在事务提交完成后确认，不能在事务方法体返回前提前确认。
库存组件的Redis异常原样传播，由任务服务处理已知动作的重试；网络超时和提交结果不明均不能当成数据库回滚。
确定回滚后可用release撤销本次预占；若数据库发现历史订单而Redis缺少历史已购标记，
原有缓存缺失由独立核对逻辑修复，不把它混同为普通release的职责错误。
`release`不能用于已创建订单的取消；取消使用独立的`restoreCancelledOrderStock`方法和脚本。

## 下单确认和释放的持久重试

`seckill_stock_sync_task`按requestId唯一，记录userId、goodsId、固定动作CONFIRM/RELEASE、
可空orderId、状态、尝试次数、下次重试时间和最近错误。
确认任务在`MiaoshaService`中与订单、购买记录同事务插入，任务插入失败也回滚下单。
原事务确定回滚并返回外层之后，由独立事务创建释放任务；UNKNOWN结果禁止创建释放任务。
重复创建释放任务不覆盖已有归属、动作和状态，已有订单的请求禁止创建释放任务。

外层在任务落库后立即同步一次。失败保留任务，`SeckillStockRetryJob`默认启动10秒后开始扫描，
每轮完成后等待5秒，每批最多50条；`RetryBackoff`与取消任务共用5/10/20/40/80/160/300秒退避策略。
执行时锁定任务行、核对订单与归属，SUCCESS或ALREADY_APPLIED标记完成；
Redis异常和NOT_READY保持待重试，记录冲突、请求不存在或归属不符标记为2，停止盲目重试。
Redis已经执行但任务完成更新失败时，原待处理任务仍在，下次Lua幂等回放后完成任务。
CONFIRM只证明数据库订单已创建，订单随后关闭也允许补确认，不改变库存。

若释放任务落库发生数据库故障，外层保留原异常并尽力直接释放；
若任务与Redis同时失败，仍需人工核对，不能声称已可靠记录该释放请求。
本机制不覆盖预扣结果不明、预扣到记录释放任务之间进程退出的窗口，
也不按超时或一次查不到订单直接释放；这部分需要后续请求状态核对和防迟到提交设计。
可用`flashbuy.seckill-stock-sync.enabled=false`关闭下单任务后台扫描。

## 取消订单的库存同步

`seckill-cancel-stock.lua`接收userId、order_info.id、goodsCount，与其他脚本共享三个Key。
检查参数、初始化、库存格式和上限后，原子加回库存，并写入
`cancelled:订单ID=用户ID:数量`。重复的相同恢复返回ALREADY_APPLIED，参数冲突返回STATE_CONFLICT。
它不检查活动是否结束，不删除用户资格、不改变PENDING/CONFIRMED状态；资格缺失时补历史已购标记。
因此取消可以先于下单确认完成，后续confirm仍只记录订单结果，不再改变库存。

数据库事务同时保存取消结果、恢复MySQL库存和同步任务，提交后才调用Redis。
任务的独立事务、行锁及Lua幂等保证多个实例和超时重试不会重复加库存。
默认每5秒扫描，失败退避5～300秒；可用`flashbuy.cancel-stock-sync.enabled=false`关闭后台扫描。
数据冲突任务标记为2并记录日志，等待人工核对，不自动覆盖缓存。

预热必须暂停并排空下单、取消。它额外加载全部已关闭订单，写入取消恢复标记，
因为数据库库存快照已包含这些订单恢复的库存；否则旧任务在预热之后执行会重复加回。
不支持流量运行中清空Key或自动重建。Redis数据丢失/回退后的整体对账仍属于后续恢复工作。

## 真实Redis集成测试

`SeckillStockRedisIntegrationTest` 使用真实Redis、真实MyBatis和隔离H2数据库，
检查预热、零库存、历史限购、20并发抢5件、同用户并发、同请求重试、时间边界及异常缓存，
以及确认/释放的重复调用、越权、BIGINT精度、20并发释放/确认和终态互斥。
测试必须使用独立临时Redis，通过环境变量指定端口：

```powershell
$env:FLASHBUY_REDIS_TEST_PORT = '临时Redis端口'
mvn test -Dtest=SeckillStockRedisIntegrationTest
Remove-Item Env:FLASHBUY_REDIS_TEST_PORT
```

未设置变量时该集成测试跳过。测试只清理固定测试商品3000000000的三个Key，
不要把该端口指向业务Redis。测试不会写本机MySQL数据库，也不会创建真实订单。

`OrderCancelStockRedisIntegrationTest`另外覆盖真实Service事务、Lua、任务重试、20并发取消、
下单取消混合、确认前取消、任务写入回滚、Redis恢复后任务状态落库失败、冷缓存取消后预热。
MySQL部分仍为隔离H2；MySQL下的热点行锁性能需要独立HTTP压测，不能由这些测试推断。

`SeckillStockSyncRedisIntegrationTest`覆盖确认/释放故障、5秒/10秒退避、任务与订单原子性、
Redis已执行但任务状态落库失败、并发重试、未知结果禁止释放，以及任务落库故障的边界。
`loadtest/stock_retry.py`用真实MySQL、Redis和应用重启验证两类已知结果任务的恢复与幂等回放。
