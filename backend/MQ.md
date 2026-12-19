# MQ 异步下单基础结构

目前已提供表、实体、枚举、Mapper XML、消息类、VO，以及 RabbitMQ 配置和可靠发送端。
发送端包括拓扑声明、持久消息、关联确认、mandatory return、确认超时、退避重试及租约恢复。
异步受理事务、下单消费者和结果查询接口留待下一阶段实现。
`POST /miaosha/do_miaosha` 仍同步下单，`SeckillDto` 和 `SeckillOrderVo` 继续按原方式使用。

异步入口采用 Redis 预扣后发送 RabbitMQ。Redis 侧已经实现，下面的 MySQL outbox 发送端是现有实现，供下一步迁移。
新入口通过 `SeckillRedisOutbox.reserve(userId, goodsId, clientRequestId)` 同时预扣和登记发送任务。
返回的服务端 requestId 用于队列消息、查结果和补偿。客户端重试使用原始尝试 ID，
服务端按用户、商品和该尝试 ID 生成稳定的 requestId。

| Redis 方法 | MQ 发送端如何使用 |
| --- | --- |
| `findDue(goodsId, nowMillis, limit)` | 批量查询到期任务。定时扫描需要覆盖活动结束后仍有待发送任务的商品 |
| `claim(goodsId, requestId, nowMillis, leaseUntilMillis)` | 领取发送资格。成功后取得消息 ID、请求 ID、用户、商品、首次预扣时间和发送轮次 |
| `markPublished(attempt)` | 收到 ACK 且未收到 mandatory return 时移除到期索引 |
| `scheduleRetry(attempt, nextAttemptAtMillis, reason)` | NACK、退回、超时或连接失败时重新排期 |
| `markReviewRequired(attempt, reason)` | 停止自动发送，保留预扣供业务核对 |

到期索引与库存位于同一个商品的 Redis 哈希槽中。发送成功只更新发送状态。
业务确认和释放会移除重试索引。若消息已发出，消费者仍须通过 MySQL 请求状态拦截迟到消息。
应用重启后可以扫描剩余任务。Redis 自身崩溃后的恢复能力取决于 Redis 持久化和部署配置。

## 初始化

新库依次执行 `sql/init.sql`、`sql/login.sql`、`sql/order.sql`、`sql/mq.sql`。
已有库执行 `sql/migrations/005_add_seckill_request_and_outbox.sql`。
两份 MQ 建表脚本相同且可重复执行，不插入业务数据。

## 请求表与消息表

`seckill_request` 保存一次购买请求，requestId 为 32 位小写十六进制 ID。
userId 取登录态，goodsId 取经校验的商品，reservedAt 取可信的成功预扣时间（北京时间）。
该时间用于后续区别合法排队请求与活动结束后才提交的新请求，不从前端或消息接收时间推断。
当前只支持每件商品一场活动；价格与活动配置在排队期间的冻结/版本校验需随消费者实现。

| 数据库状态 | 枚举名称 | 含义 |
| --- | --- | --- |
| 0 | PROCESSING | 已受理，尚无最终业务结果 |
| 1 | SUCCESS | 已创建订单，orderId 必须有值 |
| 2 | FAILED | 已确定业务失败，failureCode 必须为正数 |
| 3 | REVIEW_REQUIRED | 需要核对，不允许普通消费继续改成成功或失败 |

请求的 orderId 有唯一索引及订单外键；状态与 orderId/failureCode 组合有 CHECK 约束。
不对请求表的 `(user_id, goods_id)` 建唯一约束，因为明确失败释放后允许新的购买尝试。
限购仍由 Redis 和 `miaosha_order` 的唯一约束负责。
请求成功后取消订单，不修改本次请求曾成功创建订单的结果。

`seckill_message_outbox` 保存 `SeckillOrderMessage` 的固定 JSON payload。
messageId 为主键，requestId 唯一并关联请求表，一次请求只有一条下单消息；重发不生成新消息。
payload 使用 TEXT 保存，后续 Service 必须用 ObjectMapper 序列化并校验信封与请求一致。
数据库本身不校验 JSON 内容；没有 Mapper 方法可覆盖已保存的 payload 或请求归属。

| 数据库状态 | 枚举名称 | 含义 |
| --- | --- | --- |
| 0 | PENDING | 等待首次发送或退避重发 |
| 1 | SENDING | 已抢占本轮发送，等待回调 |
| 2 | CONFIRMED | MQ 发送已确认，不表示消费完成 |
| 3 | REVIEW_REQUIRED | 停止自动发送，等待核对 |

`next_attempt_at` 在 PENDING 时为重试时间，在 SENDING 时为本轮租约到期时间。
`attempts` 每次抢占加一，同时作为回调版本；所有日期按北京时间写入，精确到毫秒。
`updated_at` 由 Mapper 显式更新，不依赖数据库自动更新时间。

## Mapper 用法

### SeckillRequestMapper

| 方法 | 用途 |
| --- | --- |
| insertProcessing | 插入初始请求，重复 ID 抛出约束异常，不覆盖原数据 |
| selectByRequestIdAndUserId | 结果查询，带登录用户校验 |
| selectForUpdate | 消费/核对事务内锁定请求；随后核对消息中的用户与商品 |
| markSuccess | 仅 PROCESSING 可成功，且订单必须匹配 requestId/userId/goodsId |
| markFailed | 仅 PROCESSING、没有对应订单且失败码为正时可失败 |
| markReviewRequired | 将 PROCESSING 改为待核对，不覆盖终态 |

返回影响行数为 0 时，调用方必须重新核对状态，不能继续扣库存或声称结果已更新。
`markFailed` 中没有订单的检查只是额外防护，不证明未知事务已回滚。
后续消费者须在同一事务内先锁请求、再检查状态、再创建订单和写 SUCCESS/CONFIRM 任务。
确定回滚后的失败处理须重新锁请求，核对当前结果，并将 FAILED 与 RELEASE 任务同事务保存。
这些跨表事务由后续 Service 编排；Mapper 自身不会自动完成整个业务事务。

### SeckillMessageOutboxMapper

1. 在受理事务中，先 `insertProcessing`，再 `insertPending`；任一失败都回滚。
2. `selectDueMessageIds(now, limit)` 只扫描待处理 ID，不获得发送资格。
3. 查询消息的 attempts，再调用 `claimForSend(messageId, expectedAttempts, now, leaseUntil)`。
4. 只有返回 1 的发送者获得本轮资格；抢占事务先提交，再进行网络发送。
5. 本轮回调携带 `expectedAttempts + 1`，调用 `markConfirmed`、`recordFailure` 或 `markReviewRequired`。
6. 进程退出没有回调时，到期的 SENDING 可以重新抢占，attempts 再加一；旧轮次回调无法覆盖新轮次。

这套条件更新防止重复抢占及旧回调覆盖，不保证消息只投递一次。
发送超时、租约到期可能导致重复消息；消费端仍须按 requestId 幂等。
Publisher 处理 mandatory return 后再决定是否标记发送确认成功，具体流程见下文。
发送记录变化不自动修改购买请求结果，不能因 MQ 超时直接释放库存。

## 提交 DTO、消息与 VO

- `dto/SeckillSubmitDto`：goodsId 必须为正数，requestId 必须为 32 位小写十六进制字符；一次购买尝试的网络重试沿用原 ID。用户从登录态取得，不接收前端指定的 userId。
- `message/SeckillOrderMessage`：messageId、requestId、userId、goodsId；提供 Bean Validation 注解，消费者需要显式触发校验。
- `vo/SeckillSubmitVo`：requestId、status；首次受理通常返回 PROCESSING，同 requestId 重试应读取已有结果。
- `vo/SeckillResultVo`：requestId、status、orderId、failureCode；不返回 lastError、payload 或用户隐私。
- 实体的 status 为数据库整数；Service 可用 `SeckillRequestStatus.fromCode` 转换，VO 中的枚举默认序列化为名称。

这两个 VO 当前尚未接入 Controller，不能据此调用尚未实现的异步结果接口。
`SeckillSubmitDto` 供下一阶段异步受理接口使用，以 `@Valid @RequestBody` 接收；当前同步接口继续使用 `SeckillDto`。

## RabbitMQ 配置和发送端

引入 `spring-boot-starter-amqp`，版本随现有 Spring Boot 2.6.1 管理。
默认连接本机 `127.0.0.1:5672`，开发账号 `guest/guest`，使用项目专用 vhost `flashbuy`。
本机 vhost 已创建并授权；其他机器需要先创建 vhost、配置账号权限。
连接可通过 `RABBITMQ_HOST`、`RABBITMQ_PORT`、`RABBITMQ_USERNAME`、`RABBITMQ_PASSWORD`、`RABBITMQ_VHOST` 覆盖。

`RabbitMqConfig` 声明以下持久资源，启动尝试初始化，后续连接重建时 RabbitAdmin 再次声明：

| 资源 | 名称 |
| --- | --- |
| 下单交换机 | flashbuy.seckill.order.exchange |
| 下单队列 | flashbuy.seckill.order.queue |
| 下单路由键 | seckill.order.create |
| 死信交换机 | flashbuy.seckill.order.dlx |
| 死信队列 | flashbuy.seckill.order.dlq |
| 死信路由键 | seckill.order.dead |

当前队列显式使用 classic 类型，便于本机单节点学习。死信拓扑只提供路由基础，
尚未实现业务消费者、消费次数控制、死信处理和死信转发故障恢复，不能据此声称完整消费可靠性。

### 从消息表到 MQ

1. 后续受理 Service 在同一事务中保存请求和 outbox，提交完成之后调用 `SeckillMessagePublisher.publish(messageId)`。
   Publisher 会拒绝在已有业务事务中发送，避免发送未提交消息。
2. `SeckillOutboxStore.claim` 通过独立短事务抢占消息，返回时已经提交；网络发送不占用该数据库事务。
3. 校验固定 JSON 的消息 ID、请求 ID、用户与商品归属。损坏或冲突快照进入待核对，数据库查询暂不可用则退避重试。
4. 原样发送 JSON UTF-8 字节，设置持久化、messageId、correlationId=requestId 和发送轮次；不把 JSON 字符串再次序列化。
5. 每轮使用唯一 `CorrelationData(messageId:attempt)`，异步等待发送确认；默认确认超时 5 秒，发送租约 30 秒。
6. 只有 ACK 且没有 mandatory return 才标记 CONFIRMED。返回 NO_ROUTE、NACK、调用异常、确认超时都保留同一消息进行重试。
7. 一个发送轮次的确认与超时只有一个结果生效；数据库更新还校验 attempts，迟到的旧轮次不能覆盖新轮次。
8. 回调更新数据库失败则保留 SENDING。进程退出也不会丢失该记录，租约到期后扫描重发，允许重复投递同一消息。

关联确认的 returned 消息在确认 future 完成之前设置，因此不能只检查 ACK。
依据见 [Spring AMQP 关联确认与退回](https://docs.spring.io/spring-amqp/docs/2.4.x/reference/html/#template-confirms)。
发布成功仅改变消息表，请求仍为 PROCESSING；不创建订单、不确认/释放 Redis 预扣。
重复投递后的订单幂等由下一阶段消费者按 requestId 和数据库约束实现。

### 重试任务与参数

`SeckillMessagePublishJob` 默认启动 10 秒后开始，每轮完成后等待 5 秒，每批最多 50 条。
`SeckillPublisherTimeouts` 使用独立计时线程，不与 Spring 的库存同步和消息扫描调度共用线程。
发送失败沿用 `RetryBackoff` 的 5/10/20/40/80/160/300 秒策略，默认最多 10 次网络发送。
超过上限或数据损坏进入消息待核对；不会擅自将购买请求改成失败，也不会释放库存。
若发送者持续在领取后崩溃，下一次领取超过上限时直接转待核对，不再网络发送。

| 配置 | 默认值 |
| --- | --- |
| flashbuy.mq.enabled | true，可用 FLASHBUY_MQ_ENABLED 覆盖 |
| flashbuy.mq.publisher-job-enabled | true |
| flashbuy.mq.interval-ms | 5000 |
| flashbuy.mq.initial-delay-ms | 10000 |
| flashbuy.mq.batch-size | 50 |
| flashbuy.mq.confirm-timeout-ms | 5000 |
| flashbuy.mq.lease-seconds | 30，必须长于确认超时 |
| flashbuy.mq.max-attempts | 10 |

MQ 暂不可用时保留任务，避免模板内重试与持久重试重复叠加。
同一批中单条失败不会中断后续消息；数据库扫描失败记录原始异常并等待下轮。

## 后续边界与验证

本地消息表只覆盖请求和消息已落库之后的补发。
Redis 预扣后、受理事务落库前进程退出，以及预扣/提交结果不明的核对和防迟到提交仍待实现。
本步骤没有改变现有 confirm/release 任务逻辑，也没有实现超时自动释放。

`SeckillMqMapperTest` 使用真实 Mapper XML 和隔离 H2，验证归属、状态转换、订单匹配、
请求/消息事务回滚、唯一约束、扫描/租约、过期抢占、迟到回调、12 并发发送抢占。
`SeckillMessageContractTest` 验证消息校验、JSON 往返及 VO 的公开状态格式。

`SeckillMessagePublisherTest` 验证 ACK/return/NACK、确认超时与迟到结果竞争、快照校验、
查询和回调写库故障、重试上限、提交前发送保护及单条异常不阻断整批。
`SeckillMessagePublisherRabbitIntegrationTest` 使用真实 RabbitMQ 和独立 H2，验证实际 JSON 及持久化属性、
退回后恢复绑定重发、连接失败重发、12 并发抢占、过期租约、无效快照、发送上限、死信路由，
以及 ACK 写库失败后两条消息沿用相同标识（证明需要消费幂等，而不是声称恰好投递一次）。

真实 MQ 测试只有设置两个变量才运行，vhost 名必须匹配 `flashbuy_mq_test_[a-zA-Z0-9_]+`。
先创建专用测试 vhost 并授权；测试会清理其中本项目固定名称的队列，禁止使用业务 vhost：

```powershell
rabbitmqctl.bat add_vhost flashbuy_mq_test_manual_01
rabbitmqctl.bat set_permissions -p flashbuy_mq_test_manual_01 guest ".*" ".*" ".*"
$env:FLASHBUY_RABBITMQ_TEST_PORT = '5672'
$env:FLASHBUY_RABBITMQ_TEST_VHOST = 'flashbuy_mq_test_manual_01'
mvn '-Dtest=SeckillMessagePublisherTest,SeckillMessagePublisherRabbitIntegrationTest' test
```

未设置这些变量时真实 MQ 测试跳过；默认测试关闭后台 MQ 扫描，不依赖本机业务 MySQL。
验证完成后关闭测试进程，再删除自己创建的测试 vhost。现有 HTTP 压测脚本显式关闭 MQ，继续验证同步下单阶段。

2026-12-18 本机验收：完整 Maven package 共 194 项测试，0 失败、0 错误、0 跳过；
其中 9 项为真实 RabbitMQ 发送端集成测试，其数据库为隔离 H2。
另用打包应用的默认配置验证健康接口为 UP，项目 vhost `flashbuy` 中下单/死信持久队列及两条路由绑定自动声明成功。
验证未提交业务购买请求；临时测试 vhost、临时 Redis 和启动检查进程均已清理，本机 RabbitMQ 保持运行。
该结果不代表异步下单业务已经接通，也没有重新测量吞吐。

下一步将 Publisher 和定时扫描迁移到 `SeckillRedisOutbox`，再接入异步下单消费者和结果查询。
消费端与失败补偿端应按同一 requestId 锁定 MySQL 请求行。创建订单或提交失败与 RELEASE 任务时，
在该事务中写入请求终态。消费 ACK 在事务提交后执行。
