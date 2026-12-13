# 登录数据对象与账号状态

## 对象分工

| 类 | 用途 |
| --- | --- |
| `dto.LoginDto` | 接收手机号与密码，提供非空、手机号格式和密码长度校验 |
| `entity.MiaoshaUser` | 对应用户表，包括密码哈希和账号状态 |
| `vo.UserVo` | 返回用户 ID、手机号、昵称和状态，使用 `UserVo.from(user)` 转换 |
| `common.UserStatus` | `DISABLED=0`、`ENABLED=1` |
| `service.model.LoginResult` | Service 返回的用户信息与 token，Controller 将 token 写入 Cookie |
| `service.LoginTokenService` | 生成、解析、撤销 Redis 共享登录态；解析只访问 Redis |

`LoginController` 支持 JSON（`@Valid @RequestBody`）和表单（`@Valid @ModelAttribute`）两种请求。项目使用 Spring Boot 2，因此校验注解来自 `javax.validation`。

DTO 的密码不会出现在其 `toString()` 或 Jackson 序列化结果中。实体的密码哈希也被排除在 `toString()` 和 JSON 之外；接口仍应明确返回 `UserVo`。

## 登录流程中的状态检查

1. 根据手机号查询用户，SQL 中需要查询 `password_hash` 和 `status`。
2. 用户不存在或密码不匹配，返回统一的“手机号或密码错误”。
3. 密码匹配后，检查 `UserStatus.ENABLED.matches(user.getStatus())`；仅正常账号继续登录。
4. 被禁用或状态未知的账号不能创建登录态。
5. 生成随机 token，用 Redis NX + TTL 保存用户 ID，有效期 30 分钟。
6. Service 返回 `LoginResult`；Controller 设置 token Cookie，再包装 `ApiResponse<UserVo>`。JSON 不包含 token 或密码。

账号状态来自数据库，不由登录 DTO 提交。以后修改状态的接口需要独立的管理权限校验。

`GET /user/me` 通过 Redis 获取 token 对应的用户 ID，再查询数据库返回最新资料；账号禁用或删除时撤销当前 token。秒杀高频鉴权可直接复用仅访问 Redis 的 `LoginTokenService.getUserId`，不必每次查资料接口。后续若采用这种鉴权方式，账号管理功能还需同步撤销该用户的登录态或维护共享状态缓存，才能让禁用及时生效。

## 数据库初始化与升级

- 新库：依次执行 `sql/init.sql`、`sql/login.sql`，新账号默认 `status=1`。
- 已有旧库：执行 `sql/migrations/001_add_user_status.sql`，已有账号会补为正常状态。
- 升级不重置手机号、密码哈希和创建时间；重复执行保留已有状态。

`LoginDto` 的长度校验按字符计数，允许 6～64 个字符。数据库密码使用 BCrypt 哈希，客户端提交输入的原密码，由服务端调用 `matches` 校验；不要先做 MD5。当前测试密码为 ASCII 字符。

## 调用登录接口

启动应用后打开 `http://localhost:8081/login/to_login`，输入 `13800000001` / `Test123456` 可验证登录。

也可以向 `POST http://localhost:8081/login/do_login` 提交 JSON：

```json
{"mobile":"13800000001","password":"Test123456"}
```

使用 JSON 时设置 `Content-Type: application/json`；表单使用 `application/x-www-form-urlencoded`，字段名相同。

| 场景 | HTTP 状态 | code | 返回结果 |
| --- | --- | --- | --- |
| 密码正确且账号正常 | 200 | 0 | `data` 包含 ID、手机号、昵称、状态 |
| 手机号不存在或密码错误 | 401 | 20001 | 手机号或密码错误，`data` 为 null |
| 密码正确但账号禁用或状态未知 | 401 | 20002 | 账号已禁用，`data` 为 null |
| 参数缺失、格式错误或 JSON 无效 | 400 | 10000 | 参数错误，`data` 为 null |
| token 缺失、无效、过期或用户已不可用 | 401 | 40102 | 请重新登录，同时清除 Cookie |
| Redis 或数据库故障 | 503 | 10009 | 服务暂不可用，不误报过期，不清除 Cookie |

登录成功后，响应头包含 token Cookie：`HttpOnly`、`SameSite=Lax`、`Path=/`、`Max-Age=1800`；HTTPS 请求额外设置 `Secure`。Cookie 与 Redis 使用同一有效期常量，读取不会自动续期。

浏览器后续请求自动携带 Cookie。Apifox 可以手动设置 `Cookie: token=<登录返回的token>`，调用 `GET /user/me`，返回 `ApiResponse<UserVo>`。

前端遇到资料接口的 401 时提示重新登录；登录接口的 401 显示具体登录错误。登录拦截器保护 `/user/**`、`/miaosha/**`、`/order/**`，商品查询、登录接口和静态资源不在该拦截范围内。白名单规则后续实现。

## 退出当前会话

调用 `POST /login/logout`，无需请求体，浏览器自动携带 token Cookie。接口先撤销 Redis 中的当前 token，再清除 Cookie，返回 `ApiResponse<Void>`：`code=0`、`data=null`。

没有 Cookie、token 已过期或重复退出时仍返回成功。Redis 删除失败时返回 HTTP 503，不误报退出成功，也不预先清除 Cookie。退出当前会话不影响其他设备的会话。

## 验证

在 `backend` 目录运行 `mvn test`。测试覆盖密码匹配、账号状态、JSON/表单接口、Cookie 属性、token 往返、过期、禁用后撤销、退出幂等、会话隔离及 Redis 故障。接口测试使用独立的 H2 内存库和模拟 Redis，不修改本机 MySQL。

Redis 工具和连接配置已准备，保存与查询登录 token 的示例见 [REDIS.md](REDIS.md)。
