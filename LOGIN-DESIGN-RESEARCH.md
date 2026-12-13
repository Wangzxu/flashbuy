# 登录设计专项调研

日期：2026-12-13。范围仅限登录与会话管理，以下功能是后续设计建议，尚未实现。

保持当前 Redis 随机 token + HttpOnly Cookie 的方案，借鉴开源项目的行为设计与测试方法。

## 已核对的 GitHub 源码

- [RuoYi-Vue TokenService](https://github.com/yangzongzhuan/RuoYi-Vue/blob/master/ruoyi-framework/src/main/java/com/ruoyi/framework/web/service/TokenService.java)：接近过期时刷新缓存，令牌续期，在线用户权限缓存更新。
- [RuoYi-Vue SysPasswordService](https://github.com/yangzongzhuan/RuoYi-Vue/blob/master/ruoyi-framework/src/main/java/com/ruoyi/framework/web/service/SysPasswordService.java)：密码错误次数与暂时限制、正确登录后清理失败记录。
- [RuoYi-Vue SysLoginService](https://github.com/yangzongzhuan/RuoYi-Vue/blob/master/ruoyi-framework/src/main/java/com/ruoyi/framework/web/service/SysLoginService.java)：登录前校验、验证码和登录日志。
- [Sa-Token StpLogic](https://github.com/dromara/Sa-Token/blob/master/sa-token-core/src/main/java/cn/dev33/satoken/stp/StpLogic.java)：账号与 token 会话管理、强制退出、请求内复用活跃检查结果。
- [Sa-Token 超时设计](https://github.com/dromara/Sa-Token/blob/master/sa-token-doc/fun/token-timeout.md)：区分令牌总有效期与活跃超时。
- [Sa-Token 封禁说明](https://github.com/dromara/Sa-Token/blob/master/sa-token-doc/up/disable.md)：明确封禁账号与清退已有会话不是同一个动作。
- [Sa-Token 登录参数](https://github.com/dromara/Sa-Token/blob/master/sa-token-doc/up/login-parameter.md)：设备类型、并发登录、最大登录数量与退出范围。

本次阅读源码与说明，未运行这些第三方项目。下列取舍是结合瞬购当前实现的建议，不代表直接照搬对应项目代码。

## 优先一：账号级会话撤销与封禁生效

当前具体问题：拦截器只解析 Redis token 获取用户 ID；数据库 status 改为禁用后，用户如果不访问会查数据库的 /user/me，旧 token 在其他受保护接口上仍可能被放行。

建议逐步实现：

1. 先完成退出当前会话，服务端撤销 token 与清 Cookie，重复退出仍可正常处理。
2. 增加账号维度的会话索引或 authVersion，让改密、退出全部设备能撤销旧登录态。
3. 账号状态与会话有效性在统一鉴权处检查，保留 Redis 热路径，避免秒杀请求逐次查用户表。
4. 若采用 authVersion，会话保存签发时的版本，鉴权比较当前账号版本；改变版本后，旧会话被拒绝。
5. 明确数据库状态与 Redis 状态的更新顺序、故障重试和传播时效，不把两个存储的修改当成本地原子事务。

取舍：增加账号状态/版本校验会带来额外 Redis 读取；版本失效可减少逐个删除 token 的依赖，但仍需要清理旧会话记录和明确并发登录语义。

验收：两个设备、两个应用实例同时验证；在实例 A 执行全端退出后，实例 B 拒绝旧会话；禁用状态变更失败时不能向管理员谎报成功。明确撤销动作完成后的新请求边界，已进入业务处理的请求不由登录模块自动回滚。

## 优先二：阈值续期、最长会话期限与并发退出

参考 RuoYi 的临近到期刷新，以及 Sa-Token 对总有效期和活跃超时的区分。

建议策略示例：会话窗口 30 分钟；剩余不足 5 分钟且仍有合法访问时续到 30 分钟；首次登录起最多 8 小时，超时重新认证。数值应配置化，属于本项目示例策略。

注意这是按阈值更新的滑动窗口，不等同于精确记录每一次访问后的 30 分钟空闲超时。

- 续期成功后同步更新 Cookie 有效期，且有效期不得超过绝对截止时间。
- 不为每次请求都执行 SET/EXPIRE；可用原子脚本合并判断与更新，比较 Redis 写次数及请求延迟。
- 不用“先 GET 再无条件 SET”的旧会话对象续期。退出或封禁与续期并发时，不能重新创建已经撤销的 token。
- 仅对仍存在、仍有效的会话更新期限；多个请求同时续期不能突破最长有效期。

验收：临界时间续期、绝对到期、多请求同时续期、退出与续期竞争；旧 token 不能被续期请求复活。

## 优先三：登录入口的分层保护

参考 RuoYi 密码错误累计与登录预检查。

- IP 入口限流保护接口资源，账号错误累计限制持续猜密码；两者分别设计。
- 失败计数和过期时间使用原子操作，避免并发 GET + SET 丢失计数。
- 在进入 BCrypt 等昂贵密码计算前检查限制状态；密码错误与 Redis/数据库故障分开处理。
- 对高风险尝试采用短期限制、验证码或渐进退避，避免简单永久锁定被利用来阻断正常账号。
- 错误响应保持账号不存在与密码错误一致；日志不记录密码、完整 token。

验收：并发错误计数准确；限制期间不持续执行 BCrypt；用户 A 的错误记录不直接锁定用户 B；限制能自动结束；Redis 故障不会增加密码错误次数。

## 可选四：多设备会话列表与指定会话退出

参考 Sa-Token 的设备、最大登录数量和退出范围。

可以实现当前设备退出、全部设备退出、查看会话记录与移除其他设备。展示会话标识、登录时间、浏览器等元数据，不把可用于认证的完整 token 返回给前端。

设备 ID、User-Agent、IP 仅作辅助信息，不是可信身份凭证，也不据此宣称能防止账号共享或黄牛。会话数量限制同样不能替代一人一单等业务约束。

## 可选五：请求级鉴权上下文，减少重复查询

当前 /user/me 的请求先经过拦截器解析一次 token，再由 Service 再次解析 token，存在重复 Redis 查询。

参考 Sa-Token 将活跃度校验标记放入请求 storage 的做法，在瞬购中优先使用 request attribute 或明确的参数解析器传递已验证的用户 ID。保留 /user/me 的资料查询职责；账号版本等新增检查的读请求另行统计。

验收：每个请求不重复解析 token；并发请求间用户身份不串用；需要资料时才查询数据库。使用计数或监控证明减少的命令数量，性能提升数字来自自己的测试。

## 建议实施顺序与简历表达

当前会话退出 → 账号级撤销/封禁 → 阈值续期 → 登录入口保护。多设备管理和请求上下文按时间补充。

完成并验证后，可表述为：

- 基于 Redis 实现可撤销共享登录态，支持账号禁用、改密与多端会话失效，减少高频鉴权对 MySQL 的依赖。
- 设计阈值续期与绝对有效期，处理并发续期和退出竞争，降低无效 Redis 写入并限制会话最长存活时间。
- 基于账号与来源维度实现登录保护，使用原子失败计数与临时限制，区分密码错误和基础设施故障。

简历应同时具备具体实现、可复现测试和设计取舍；本文件不代表上述能力已在项目完成。
