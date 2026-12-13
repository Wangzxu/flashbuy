# GitHub 调研：瞬购的功能与设计路线

调研日期：2026-12-13。基于当前商品查询、登录和拦截器的实现，选择后续值得亲手完成、可用并发或故障测试证明的功能。以下是设计建议，不代表项目已经实现。

## 参考源码

1. [macrozheng/mall 订单服务](https://github.com/macrozheng/mall/blob/master/mall-portal/src/main/java/com/macro/mall/portal/service/impl/OmsPortalOrderServiceImpl.java)：库存锁定、支付、取消、延迟关单。
2. [mall 延迟关单消费者](https://github.com/macrozheng/mall/blob/master/mall-portal/src/main/java/com/macro/mall/portal/component/CancelOrderReceiver.java)：从消息触发取消。
3. [xxinjie21/Flash-Sale-System 订单服务](https://github.com/xxinjie21/Flash-Sale-System/blob/master/src/main/java/com/flashsale/service/impl/OrderServiceImpl.java)：消息建单、去重、数据库库存扣减、超时处理。
4. [该项目消息消费者](https://github.com/xxinjie21/Flash-Sale-System/blob/master/src/main/java/com/flashsale/mq/OrderMessageConsumer.java)：ACK、重试、死信、失败补偿。
5. [该项目秒杀服务](https://github.com/xxinjie21/Flash-Sale-System/blob/master/src/main/java/com/flashsale/service/impl/SeckillServiceImpl.java)：用户与活动限流、限购标记及失败释放。
6. [该项目库存预热](https://github.com/xxinjie21/Flash-Sale-System/blob/master/src/main/java/com/flashsale/service/impl/ProductServiceImpl.java)：使用 setIfAbsent 避免覆盖正在扣减的库存。
7. [xiaoyeshenger/seckill 库存 Lua](https://github.com/xiaoyeshenger/seckill/blob/master/order/order-service/src/main/resources/lua/stock-reduce.lua)：库存检查与扣减组合执行。
8. [Flash-Sale-System 压测材料](https://github.com/xxinjie21/Flash-Sale-System/blob/master/loadtest/README.md)：用户数据准备、请求分布、成交数、尾延迟和终态核对。

本次核对了静态源码；没有运行这些第三方项目，也没有复现其压测数字。采用其功能思路时，仍需验证我们自己的事务、幂等与失败边界。

## 先建立同步下单基线

条件扣库存、创建订单和限购约束放在同一个 MySQL 本地事务中。价格和用户身份从服务端获取，数据库唯一约束守住每用户每活动的购买规则。查询订单时检查归属。

## 1. 订单状态转换、超时关闭、库存只释放一次

业务问题：用户占库存不付款；支付与超时任务同时执行；同一个关闭任务被执行多次。

实现建议：

- 定义 PENDING、PAID、CLOSED 三种状态，第一轮用模拟支付，不接真实支付机构。
- 支付和关闭都使用 `WHERE id=? AND status='PENDING'` 条件更新，检查影响行数；仅成功转换状态的一方执行后续业务。
- 关闭订单与数据库库存返还放在同一个事务中，重复关闭不重复返还。
- 先用定时扫描 `status + expire_time` 索引处理超时订单，再按需要替换成延迟消息。保留扫描兜底，覆盖服务停机后的到期订单。

阅读所得：mall 的 cancelOrder 展示了先查未付款、再按主键更新的流程。我们的版本要明确通过带状态条件的 UPDATE 处理竞争，不能仅依赖先查后改。

验收：同一订单并发支付与关闭，只产生一个合法终态；重复执行关闭任务十次，库存只返还一次；服务停机再启动，已到期订单最终被处理。

## 2. 请求幂等与可查询结果

业务问题：客户端超时后重试，但第一次请求可能已经创建订单；只提示“重复请求”不能告诉用户原单是否成功。

实现建议：

- 给下单请求增加 requestId，同一用户重试相同请求时返回原订单或原处理状态。
- 用 `(user_id, request_id)` 唯一约束识别同一请求；用 `(user_id, activity_id)` 等业务约束守住限购，两者用途不同。
- 增加按 requestId 查询结果的接口，后续异步化后区分 PROCESSING、SUCCESS、FAILED。
- MQ 消费按稳定业务编号和数据库约束幂等；查询是否存在只是快速路径，最终还要处理并发插入冲突。

验收：同一请求并发重试 100 次，只创建一个订单并只扣一次库存；不同 requestId 仍不能绕过活动限购。

## 3. 活动资格与用户/活动双维度限流

业务问题：单个用户连续刷接口；很多用户同时把某个活动打满；只有特定用户能参与某场活动。

实现建议：

- 普通账号状态与活动资格分开。若采用账号白名单，将资格绑定活动，不把正常账号强行改成一种白名单状态。
- 用户限流控制单账号频率；活动限流控制总入口压力，拒绝返回 HTTP 429。
- key 带明确维度，避免 userId 与 activityId 相同而误用同一个计数器。
- 使用 Redis Lua 或成熟组件实现原子限流；阈值通过本机压测确定。
- 一人一单按活动维度建模，避免同一商品下一场活动仍被上一场的记录永久限制。

验收：用户 A 高频请求受限，不误伤正常的用户 B；活动总入口仍有上限；无资格用户不能参与，但能正常浏览商品。

## 4. 异步订单的失败恢复与幂等补偿

业务问题：Redis 已预扣，但消息未发出；数据库已提交，但消费者尚未 ACK 就崩溃；失败处理重复执行导致多次回补。

实现建议：

- 建立可追踪的受理/预占编号，把业务状态与订单结果关联起来。
- MQ 使用发送确认、消费成功后 ACK、有限重试和失败队列；消费幂等依靠数据库约束。
- 补偿先竞争预占状态，只允许符合条件的记录从待处理转为已释放，再执行库存恢复；重复补偿不重复加库存。
- 数据库事务内的 outbox 可以解决数据库提交后发消息的窗口，但不能自动解决 Redis 预扣到持久化记录之间的窗口；这部分仍需可恢复记录、超时核对及明确故障策略。

验收：重复投递不重复建单；提交后模拟 ACK 前崩溃可以恢复；同一笔失败反复处理不增加额外库存；失败记录可查询。

参考 [RabbitMQ 可靠性说明](https://www.rabbitmq.com/docs/reliability)：确认与重投需要消费者配合，不能假设只收到一次消息。参考 [Redis Lua 说明](https://redis.io/docs/latest/develop/programmability/eval-intro/)：脚本的原子执行范围在 Redis 内，不会覆盖 MySQL 与 MQ。

## 5. 库存预热、重启保护与核对

业务问题：应用多实例启动时重复初始化库存；Redis 库存丢失；数据库订单仍在落库时强行刷新缓存，覆盖在途预占。

实现建议：

- 首次活动预热使用条件写入，实例重启保留已有库存。
- 区分“已售罄”与“库存 key 缺失”，后者返回明确的暂不可用状态。
- key 丢失后的重建需要考虑仍在途的预占，不能在活动中直接用数据库库存覆盖 Redis。
- 先提供核对报告，再设计受控重建流程；按活动统计初始量、可售量、有效订单与在途预占，并明确避免重复计数。

验收：两个应用实例先后启动不会把已扣库存恢复；库存 key 丢失时不会被当作零库存或自动放大库存；恢复后有核对结果。

## 推荐顺序与交付证据

同步下单基线 → 请求幂等 → 状态转换与超时关单 → 双维度限流/活动资格 → Redis 预扣与 MQ → 补偿和重建。

前一阶段验证通过再进入下一阶段。每一阶段保留：复现步骤、SQL/核心实现、并发或故障测试结果，以及为什么选择这种方案的说明。

压测统计 HTTP 成功率之外，还要统计真实建单量、重复请求、售罄拒绝、限流拒绝、系统错误、P95 延迟及库存终态。对比 MySQL 同步下单、Redis 入口控制、MQ 异步化，使用相同机器和业务数据。简历中的数字只来自本项目自己的可复现测试。
