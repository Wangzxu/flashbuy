# 学习数据库

- 数据库：`flashbuy`
- 地址：`127.0.0.1:3306`
- 字符集：`utf8mb4`
- 表：`goods`（基础商品）、`miaosha_goods`（秒杀商品）、`miaosha_user`（登录用户）、`order_info`（订单）、`miaosha_order`（秒杀购买记录）
- 异步下单基础表：`seckill_request`（购买请求）、`seckill_message_outbox`（待发送消息）。消息发送端已接入，异步受理和消费者待实现，接口仍为同步下单。
- 关联：`goods.id = miaosha_goods.goods_id`
- 当前约定每件商品只有一条秒杀记录，通过 `goods_id` 的唯一索引保证。

## 初始化

使用 MySQL 命令行登录，密码由交互提示输入：

```powershell
mysql --default-character-set=utf8mb4 -h 127.0.0.1 -P 3306 -u root -p
```

进入 MySQL 后执行（使用正斜杠）：

```sql
SOURCE F:/java_dev/projects/miaosha/flashbuy/backend/sql/init.sql;
SOURCE F:/java_dev/projects/miaosha/flashbuy/backend/sql/login.sql;
SOURCE F:/java_dev/projects/miaosha/flashbuy/backend/sql/order.sql;
SOURCE F:/java_dev/projects/miaosha/flashbuy/backend/sql/mq.sql;
```

也可以在 Navicat 中打开 `init.sql`，连接本机 MySQL 后执行完整脚本。

脚本会创建学习库和两张表，并插入各 5 条数据。已有的相同主键或同商品活动会保留原数据；重复执行不会清表、重置库存或刷新活动时间。

`login.sql` 会另外创建登录用户表，并插入两个测试账号。已有相同 ID 或手机号的用户会保留原数据和密码。

`order.sql` 创建两张订单表，不插入订单样例。`miaosha_order.order_id` 关联
`order_info.id`，`(user_id, goods_id)` 唯一约束防止同一用户重复购买同一秒杀商品。
订单通过下单接口生成，接口及事务说明见 [../ORDER.md](../ORDER.md)。

`order_info.request_id` 关联Redis预扣请求，类型为允许空值的`CHAR(32)`，有唯一索引
`uk_order_info_request_id`。历史订单和尚未接入预扣的下单流程可以继续写入`NULL`；
接入后由Service生成32位小写十六进制UUID并设置到`OrderInfo.requestId`。
`OrderMapper.selectOrderByRequestId(requestId)`供后端核对订单，返回`OrderInfo`或`null`。
查询不到订单不代表事务已回滚，不能仅凭这个结果释放Redis库存。

已有订单表需执行增量迁移；仅重新执行`order.sql`不会更新已有表：

```sql
SOURCE F:/java_dev/projects/miaosha/flashbuy/backend/sql/migrations/002_add_order_request_id.sql;
```

该迁移可重复执行，保留历史订单和已有请求ID。

取消库存同步需要`order_cancel_stock_task`表，与关闭订单、恢复MySQL库存在同一事务创建任务。
新库执行`order.sql`即可；已有库执行：

```sql
SOURCE F:/java_dev/projects/miaosha/flashbuy/backend/sql/migrations/003_add_order_cancel_stock_task.sql;
```

任务状态为0待同步、1完成、2数据冲突待人工核对。定时任务每5秒扫描到期记录，
失败按5秒到300秒退避；同一订单通过行锁和Redis恢复标记去重。

下单CONFIRM/RELEASE持久重试使用`seckill_stock_sync_task`表，requestId为主键，
状态同样为0待处理、1完成、2冲突待核对。CONFIRM任务与订单同事务提交；
RELEASE任务只在原事务确定回滚之后另行提交，orderId为空。
已有库执行以下迁移；新库已包含在`order.sql`中：

```sql
SOURCE F:/java_dev/projects/miaosha/flashbuy/backend/sql/migrations/004_add_seckill_stock_sync_task.sql;
```

MQ 异步下单第一步新增 `seckill_request` 和 `seckill_message_outbox`，已有库执行：

```sql
SOURCE F:/java_dev/projects/miaosha/flashbuy/backend/sql/migrations/005_add_seckill_request_and_outbox.sql;
```

`mq.sql` 与该迁移提供相同的表结构，可重复执行，不插入请求或消息样例，不修改已有订单和库存。
请求状态为 0 处理中、1 成功、2 确定失败、3 待核对；消息状态为 0 待发送、1 发送中、2 发送已确认、3 待核对。
请求与消息同事务插入，同一个 requestId 只允许一条下单消息。消息发送确认不等于下单成功。
字段、Mapper 方法和后续事务边界见 [../MQ.md](../MQ.md)。

## 登录测试账号

| 手机号 | 测试密码 | 昵称 |
| --- | --- | --- |
| `13800000001` | `Test123456` | 测试用户一 |
| `13800000002` | `Test123456` | 测试用户二 |

上述账号是本地学习用的样例。数据库只保存 BCrypt 哈希；登录代码应通过 `matches(输入密码, 数据库哈希)` 校验，不能重新生成随机哈希后直接比较字符串。

用户表字段为 `id`、`mobile`、`password_hash`、`nickname`、`status`、`create_time`，手机号有唯一索引。`status` 为 `1` 表示正常、`0` 表示禁用，默认正常。用户接口返回的 VO 不包含 `password_hash`。

已有旧版用户表时，执行下面的升级脚本增加状态字段；`CREATE TABLE IF NOT EXISTS` 不会自动更新已存在的表结构：

```sql
SOURCE F:/java_dev/projects/miaosha/flashbuy/backend/sql/migrations/001_add_user_status.sql;
```

升级脚本可以重复执行，不修改已有账号信息或状态值。

## 测试商品

| 商品ID | 商品 | 原价 | 秒杀价 | 秒杀库存 | 初始化时的场景 |
| --- | --- | --- | --- | --- | --- |
| 1 | iPhone X | 3299.00 | 1999.00 | 10 | 进行中 |
| 2 | 华为 Mate 10 | 2799.00 | 1699.00 | 20 | 进行中 |
| 3 | 小米 6 | 1999.00 | 999.00 | 15 | 未开始 |
| 4 | iPhone 8 | 2499.00 | 1299.00 | 5 | 已结束 |
| 5 | iPhone X 售罄样例 | 3299.00 | 1999.00 | 0 | 进行中、已售罄 |

活动时间按首次初始化的北京时间生成，随着真实时间经过，活动状态会变化。图片路径都对应 `frontend/static/img` 中已有的图片。

## 今天需要理解的字段

- 商品接口中的 ID 使用 `goods.id`，不是秒杀记录的 `miaosha_goods.id`。
- `goods.goods_stock` 是普通库存；`miaosha_goods.stock_count` 是秒杀库存。商品列表展示秒杀库存时使用后者。
- 价格使用 `DECIMAL(10,2)`，Java 对应 `BigDecimal`。
- 活动时间是按北京时间解释的 `DATETIME`，Java 可对应 `LocalDateTime`。

后端已配置此数据库，并加入 MyBatis Starter 与 MySQL 驱动。本机密码放在自动导入的 `application-local.yml` 中，查询接口继续按当天任务实现和验证。
