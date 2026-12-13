# Redis 工具使用

项目使用 Spring Boot 自动配置的 `StringRedisTemplate`，key 和 value 都是可读的字符串。通过构造方法注入 `RedisUtil`，无需自己创建连接或编写 Redis 配置类。

## 本机连接

默认连接 `127.0.0.1:6379`，数据库为 `0`，连接信息在 `application.yml`。支持 `REDIS_HOST`、`REDIS_PORT`、`REDIS_DATABASE`、`REDIS_PASSWORD` 环境变量。密码也可放在被 Git 忽略的 `application-local.yml` 中的 `spring.redis.password`。

本机已有 `D:/Redis/redis-server.exe`。开发时可以启动现有 Redis 服务，或者在终端运行（前台运行，终端需保持打开）：

```powershell
& 'D:/Redis/redis-server.exe' --bind 127.0.0.1 --port 6379
```

## 登录 token 示例

在 Service 中注入：

```java
private final RedisUtil redisUtil;

public UserServiceImpl(RedisUtil redisUtil) {
    this.redisUtil = redisUtil;
}
```

若 Service 已有其他构造参数，将 `RedisUtil` 加到现有构造方法中。

```java
String key = RedisKeys.loginToken(token);

// 保存用户ID，30分钟后自动失效。
redisUtil.set(key, String.valueOf(user.getId()), Duration.ofMinutes(30));

// 查询：过期或不存在时返回 null，交由登录校验处理。
String userId = redisUtil.get(key);

// 退出登录：删除对应 token。
redisUtil.delete(key);
```

相关导入：

```java
import com.flashbuy.common.RedisKeys;
import com.flashbuy.util.RedisUtil;
import java.time.Duration;
```

## 方法说明

| 方法 | 作用 |
| --- | --- |
| `set(key, value, ttl)` | 设置字符串和有效期，覆盖已有内容 |
| `get(key)` | 读取字符串，未命中返回 null |
| `setIfAbsent(key, value, ttl)` | 仅在 key 不存在时设置，值和有效期一起设置 |
| `exists(key)` | 判断是否存在 |
| `delete(key)` | 删除，返回是否删到 key |
| `expire(key, ttl)` | 更新已有 key 的有效期 |
| `getExpireSeconds(key)` | 查询剩余秒数，-2 不存在、-1 无过期时间 |
| `increment(key, delta)` | 原子增减整数，负数表示减少 |

`increment` 新建计数 key 时不会设置有效期；需要限流等“计数 + 有效期”的组合原子操作时，应单独设计 Lua 脚本。`setIfAbsent` 是基础操作，不能直接当作完整的分布式锁。

工具对 Redis 异常不做吞掉或伪装处理，连接失败会抛出异常，避免把 Redis 故障误判为“未登录”。
