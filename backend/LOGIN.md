# 登录数据对象与账号状态

## 对象分工

| 类 | 用途 |
| --- | --- |
| `dto.LoginDto` | 接收手机号与密码，提供非空、手机号格式和密码长度校验 |
| `entity.MiaoshaUser` | 对应用户表，包括密码哈希和账号状态 |
| `vo.UserVo` | 返回用户 ID、手机号、昵称和状态，使用 `UserVo.from(user)` 转换 |
| `common.UserStatus` | `DISABLED=0`、`ENABLED=1` |

`LoginController` 支持 JSON（`@Valid @RequestBody`）和表单（`@Valid @ModelAttribute`）两种请求。项目使用 Spring Boot 2，因此校验注解来自 `javax.validation`。

DTO 的密码不会出现在其 `toString()` 或 Jackson 序列化结果中。实体的密码哈希也被排除在 `toString()` 和 JSON 之外；接口仍应明确返回 `UserVo`。

## 登录流程中的状态检查

1. 根据手机号查询用户，SQL 中需要查询 `password_hash` 和 `status`。
2. 用户不存在或密码不匹配，返回统一的“手机号或密码错误”。
3. 密码匹配后，检查 `UserStatus.ENABLED.matches(user.getStatus())`；仅正常账号继续登录。
4. 被禁用或状态未知的账号不能创建登录态。
5. 当前直接返回 `ApiResponse.success(UserVo.from(user))`；token、Redis 登录态、Cookie 后续实现。

账号状态来自数据库，不由登录 DTO 提交。以后修改状态的接口需要独立的管理权限校验。

登录态校验时也需要确认账号仍处于正常状态；如果缓存用户状态，需要在禁用账号时同步失效登录态，才能让禁用及时生效。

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
| 手机号不存在或密码错误 | 200 | 20001 | 手机号或密码错误，`data` 为 null |
| 密码正确但账号禁用或状态未知 | 200 | 20002 | 账号已禁用，`data` 为 null |
| 参数缺失、格式错误或 JSON 无效 | 400 | 10000 | 参数错误，`data` 为 null |

当前完成账号密码校验，成功后页面显示提示；尚未保存登录态，因此后续请求不会自动识别当前用户。

## 验证

在 `backend` 目录运行 `mvn test`。测试覆盖密码匹配、账号状态、JSON/表单接口、参数校验和响应字段；接口测试使用独立的 H2 内存库执行真实 MyBatis 查询，不修改本机 MySQL。

Redis 工具和连接配置已准备，保存与查询登录 token 的示例见 [REDIS.md](REDIS.md)。
