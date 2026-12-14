# 学习数据库

- 数据库：`flashbuy`
- 地址：`127.0.0.1:3306`
- 字符集：`utf8mb4`
- 表：`goods`（基础商品）、`miaosha_goods`（秒杀商品）、`miaosha_user`（登录用户）、`order_info`（订单）、`miaosha_order`（秒杀购买记录）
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
```

也可以在 Navicat 中打开 `init.sql`，连接本机 MySQL 后执行完整脚本。

脚本会创建学习库和两张表，并插入各 5 条数据。已有的相同主键或同商品活动会保留原数据；重复执行不会清表、重置库存或刷新活动时间。

`login.sql` 会另外创建登录用户表，并插入两个测试账号。已有相同 ID 或手机号的用户会保留原数据和密码。

`order.sql` 创建两张订单表，不插入订单样例。`miaosha_order.order_id` 关联
`order_info.id`，`(user_id, goods_id)` 唯一约束防止同一用户重复购买同一秒杀商品。
订单通过下单接口生成，接口及事务说明见 [../ORDER.md](../ORDER.md)。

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
