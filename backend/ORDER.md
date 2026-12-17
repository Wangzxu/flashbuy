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
当前下单创建待支付订单，取消后关闭并恢复库存，保留秒杀购买记录和限购资格；支付流程尚未实现。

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
下单同时写入CONFIRM同步任务，随订单一起提交，提交完成后由外层立即尝试确认Redis。
明确回滚后在独立事务中记录RELEASE任务，再尝试释放；失败由定时任务按指数退避重试。
相关表为`seckill_stock_sync_task`，需执行004迁移；结果不明时不自动释放。
MyBatis 插入 `order_info` 时需使用 `useGeneratedKeys="true" keyProperty="id"`，
获得订单 ID 后再写入 `miaosha_order.order_id`。

### GET /order/detail/{orderId}

通过路径接收订单 ID，无需额外 DTO，返回 `ApiResponse<OrderDetailVo>`。
查询时同时限制 `order_info.id = orderId` 和 `order_info.user_id = loginUserId`，
防止访问其他用户的订单。

Mapper 已提供 `OrderMapper.selectOrderByIdAndUserId(orderId, userId)`，返回 `OrderInfo`，
不存在或不属于当前用户时返回 `null`。Service 应先处理查不到订单的情况，
再用 `GoodsMapper.selectGoodsBaseById(order.getGoodsId())` 读取基础商品的图片。
基础商品查询不关联秒杀活动表，不要求活动仍然存在或处于进行中。
组装 `OrderDetailVo` 时，`orderId` 取 `order.id`，名称、成交单价、数量、状态和时间
均取订单快照；仅图片取基础商品信息，基础商品查不到时可保留图片为空。
订单详情的 `OrderService` 和 `OrderController` 已实现，复用 `/order/**` 的登录拦截器。
HTTP 状态约定：未登录或 token 失效为 401；订单不存在或属于其他用户为 404，
业务码统一为 `ORDER_NOT_EXIST`；订单 ID 非正数、非数字或超出 Long 范围为 400 和
`PARAM_ERROR`；数据库故障记录完整日志，返回 500 和 `SYSTEM_DB_ERROR`。

当前 `miaosha_goods.goods_id` 唯一，每件商品只对应一场秒杀。
未来支持多场活动时，应改为按用户与活动 ID 限购。

### POST /order/cancel/{orderId}

取消订单的 Service、Controller 和 Mapper 已实现。Mapper 操作如下：

| 方法 | 作用 |
| --- | --- |
| `OrderMapper.selectOrderForUpdate(orderId, userId)` | 锁定查询自己的订单，不存在或属于别人时返回 `null` |
| `OrderMapper.closeUnpaidOrder(orderId, userId)` | 只将自己的待支付订单从0改为2，成功修改返回1，未修改返回0 |
| `GoodsMapper.restoreStock(goodsId, goodsCount)` | 恢复秒杀库存，数量必须大于0；无活动记录或数量非法返回0 |

三个操作必须放入同一个 Service 事务中，`FOR UPDATE` 的锁才会持有到事务结束。
锁定读取后，已关闭订单直接幂等成功，已支付订单拒绝取消；待支付订单才尝试条件关闭。
仅在本次关闭影响行数为1时调用恢复库存，商品ID和数量取自订单。
库存恢复影响行数不为1时应抛异常，使关闭订单也回滚。
恢复库存方法本身不去重，避免重复恢复依靠订单状态条件更新和事务。
保留订单和秒杀购买记录，取消后仍按当前限购规则禁止再次秒杀同一商品。
成功返回 `ApiResponse<Void>`；已关闭订单重复请求也返回成功，不再次恢复库存。
订单不存在或属于他人返回404；已支付等非待支付状态返回400和 `ORDER_CANNOT_CANCEL`。
关闭订单或恢复库存更新行数不为1时抛出数据库异常，记录日志并返回500。

Redis同步由`OrderCancelTransactionService`和`OrderCancelStockSyncService`分两步完成：
关闭订单、恢复MySQL库存、插入`order_cancel_stock_task`在同一个数据库事务内。
外层`OrderServiceImpl.deleteOrder`不加事务，等待数据库方法提交并释放连接后尝试同步Redis。
Redis失败不把已经提交的取消返回成失败；任务持久保留，由定时扫描和重复取消请求重试。
`seckill-cancel-stock.lua`使用`cancelled:orderId=userId:goodsCount`去重，
仅恢复库存，不删除用户资格，也不把请求状态改成RELEASED；下单确认尚未完成时也可取消。

任务写入失败会回滚订单关闭和MySQL库存恢复，不执行Redis恢复。
Redis执行成功但任务完成状态写入失败时，下一次Lua返回ALREADY_APPLIED，不重复加库存。
任务状态2代表数据冲突，应先核对缓存和订单，不能直接删恢复标记并重试。
升级前已关闭的旧订单不会自动回填任务；应在暂停并排空下单和取消后受控重建缓存。

### GET /order/list?page=1&size=10

复用 `order_info` 表和 `OrderInfo` 实体，无需新增表。

| 类型/方法 | 职责 |
| --- | --- |
| `OrderListDto` | GET查询参数：page默认1且至少1，size默认10且范围1～50 |
| `OrderListVo` | 一条订单概要：订单ID、商品ID、名称、数量、成交单价、状态、创建时间 |
| `PageResult<OrderListVo>` | records当前页记录、total总条数、page页码、size每页条数 |
| `OrderMapper.countOrdersByUserId(userId)` | 统计本人所有状态的订单数量，返回long |
| `OrderMapper.selectOrderPage(userId, offset, size)` | 查询本人当前页订单，返回List<OrderInfo> |

两个查询都必须使用拦截器提供的用户ID，DTO不包含用户ID。
排序固定为 `create_time DESC, id DESC`，名称和成交单价始终取订单快照。
此列表是概要，不关联商品或活动表，完整商品图片及支付时间通过详情接口查询。

Controller 接入时使用 `@Valid @ModelAttribute OrderListDto dto`，
Service 计算 `long offset = (dto.getPage() - 1L) * dto.getSize()`，
避免先按int相乘产生溢出。Mapper的offset从0开始，不能直接传页码。
查询结果由Service转换成 `OrderListVo`，再用
`new PageResult<>(records, total, dto.getPage(), dto.getSize())` 组装分页响应，
Controller 返回 `ApiResponse<PageResult<OrderListVo>>`。
参数绑定及Bean Validation失败由订单异常处理器返回400和PARAM_ERROR。

没有订单时正常成功返回 `total=0, records=[]`；超出最后一页时保留实际total并返回空records，
这两种情况都不是“订单不存在”。列表包括待支付、已支付和已关闭订单。
列表接口的 Service 和 Controller 已接入：使用当前登录用户查询总数及当前页，
将实体转换成列表VO后，返回 `ApiResponse<PageResult<OrderListVo>>`。
