# 同步秒杀下单基础结构

先执行 `sql/init.sql`、`sql/login.sql`，再执行 `sql/order.sql`。
`order.sql` 可以重复执行，不清空已有数据。它不会升级已经存在的旧版订单表，
已有表的结构变更应另写迁移脚本。

## 数据结构

| 表 | 实体 | 职责 |
| --- | --- | --- |
| `order_info` | `OrderInfo` | 保存用户、商品、成交单价、数量、状态和时间 |
| `miaosha_order` | `MiaoshaOrder` | 关联订单，通过 `uk_user_goods` 防止同一用户重复秒杀同一商品 |

商品名称和成交单价保存下单时的快照；历史订单不随商品改名、改价而变化。
所有金额使用 `BigDecimal` 对应 MySQL `DECIMAL(10, 2)`。
`OrderDetailVo.goodsImg` 后续从商品表查询，并非历史图片快照。
订单状态定义在 `OrderStatus`：`UNPAID(0)`、`PAID(1)`、`CLOSED(2)`。
当前下单创建待支付订单，支付、关闭和取消后能否重购等规则尚未实现。

## 已实现的 Mapper

| 方法 | 作用 |
| --- | --- |
| `GoodsMapper.selectGoodsById(Long goodsId)` | 查询商品和秒杀信息，未找到返回 `null` |
| `MiaoshaOrderMapper.selectMiaoshaOrder(Long userId, Long goodsId)` | 查询当前用户是否购买过，未找到返回 `null` |
| `GoodsMapper.reduceStock(Long goodsId)` | 条件扣减秒杀库存，返回受影响行数 |
| `OrderMapper.insertOrder(OrderInfo order)` | 创建订单，主键回填到 `order.id` |
| `MiaoshaOrderMapper.insertMiaoshaOrder(MiaoshaOrder order)` | 创建秒杀购买记录，主键回填到 `order.id` |

两种插入方法返回的是受影响行数，不是订单 ID；订单 ID 从传入对象的 `getId()` 获取。
插入订单时，Service 需要填好创建时间、数量、状态和数据库查到的成交单价。
Mapper 不处理业务提示，不吞掉唯一约束等数据库异常；事务和异常转换由上层负责。

异常路径额外使用 `selectMiaoshaOrderForUpdate(userId, goodsId)`：
秒杀购买记录插入发生重复键异常时，通过锁定查询确认当前用户是否已有购买记录。
MySQL 默认的可重复读隔离级别下，普通查询可能仍看到旧快照，所以这里使用 `FOR UPDATE` 当前读。
确认重复购买时抛出携带原始原因的 `SeckillException(REPEAT_SECKILL, cause)`；
没有购买记录则继续抛出原数据库异常，不把其他唯一约束错误伪装成重复购买。
若确认查询也失败，将确认失败作为 suppressed exception 保留在原异常中。

秒杀异常处理器仅作用于 `MiaoshaController`：业务失败返回 HTTP 400，
参数错误返回 HTTP 400 和 `PARAM_ERROR`；数据库异常在事务回滚后记录完整日志，
返回 HTTP 500 和 `SYSTEM_DB_ERROR`，响应不包含内部 SQL 或异常堆栈。

## 接口说明

### POST /miaosha/do_miaosha

请求使用 `SeckillDto`，仅包含 `goodsId`，需要在 Controller 上使用 `@Valid`。
登录用户从 `@RequestAttribute("loginUserId") Long userId` 获取。
数量由后端固定为 1，价格取数据库中的秒杀价格，状态为待支付。
返回 `ApiResponse<SeckillOrderVo>`，包含 `orderId`。

在同一个 `@Transactional` Service 方法中完成条件扣库存、插入订单、插入秒杀购买记录。
扣库存 SQL 必须带 `stock_count > 0`，并检查更新行数。
重复购买的查询只用于提前提示，最终由唯一约束兜底。
唯一约束冲突等创建失败必须使整个事务回滚，避免扣库存后没有订单。
若要转换数据库异常为业务提示，不要在事务方法中吞掉异常后正常返回。
MyBatis 插入 `order_info` 时需使用 `useGeneratedKeys="true" keyProperty="id"`，
获得订单 ID 后再写入 `miaosha_order.order_id`。

### GET /order/detail/{orderId}

通过路径接收订单 ID，无需额外 DTO，返回 `ApiResponse<OrderDetailVo>`。
查询时同时限制 `order_info.id = orderId` 和 `order_info.user_id = loginUserId`，
防止访问其他用户的订单。

当前 `miaosha_goods.goods_id` 唯一，每件商品只对应一场秒杀。
未来支持多场活动时，应改为按用户与活动 ID 限购。
