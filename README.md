# 瞬购 FlashBuy

一个用于亲手学习 Java 后端的秒杀项目。前端复用原项目，后端从基础架构开始逐步实现。

目前已接入 MySQL、MyBatis 和 Redis，包含商品列表、商品详情、用户登录、当前用户查询、退出登录、同步秒杀下单、本人订单详情、取消订单和订单分页列表。登录采用 Redis 共享 token 与 HttpOnly Cookie；下单已接入Lua预扣、MySQL事务和提交确认。取消订单通过数据库持久任务、提交后的Lua恢复和定时重试同步Redis库存，按订单ID去重并保留限购资格。前端购买联调和消息队列按学习计划继续实现。

登录 DTO、用户实体、用户 VO 与账号状态的使用说明见 [backend/LOGIN.md](backend/LOGIN.md)。

Redis 工具类和登录 token 的使用示例见 [backend/REDIS.md](backend/REDIS.md)。

Redis 库存预热、Lua 预扣、确认、失败释放和取消库存同步说明见 [backend/SECKILL-REDIS.md](backend/SECKILL-REDIS.md)。确认、明确回滚后的释放、取消库存同步均已接入持久任务与指数退避重试；预扣及事务结果不明的自动核对仍待实现。

同步秒杀的表结构、Mapper、异常处理与接口约定见 [backend/ORDER.md](backend/ORDER.md)。

本机压测脚本、隔离测试数据和资源保护说明见 [backend/loadtest/README.md](backend/loadtest/README.md)，实测报告保存在 `backend/loadtest/reports/`。

MQ 异步下单已提供请求/消息表及 RabbitMQ 发送端，支持持久消息、发送确认、退回处理、确认超时和退避重试，见 [backend/MQ.md](backend/MQ.md)。异步受理、消费者和结果查询待实现，当前下单接口仍同步返回订单号。

## 代码来源

前端页面、静态资源及部分学习参考代码来源于 [qiurunze123/miaosha](https://github.com/qiurunze123/miaosha)。本仓库独立记录「瞬购」的后端学习过程，保留复用文件中的原有作者声明。

## 目录

```text
flashbuy/
├── frontend/
│   ├── templates/                 原项目 Thymeleaf 模板
│   └── static/                    原项目静态页面、JS、CSS、图片和字体
└── backend/
    ├── pom.xml                    独立 Maven 项目，不依赖原仓库父 POM
    └── src/
        ├── main/
        │   ├── java/com/flashbuy/
        │   │   ├── FlashBuyApplication.java
        │   │   ├── config/        Spring MVC 等配置
        │   │   ├── controller/    HTTP 接口
        │   │   ├── service/       业务逻辑
        │   │   ├── mapper/        MyBatis 数据访问
        │   │   ├── entity/        数据库实体
        │   │   ├── dto/           请求参数对象
        │   │   ├── vo/            响应视图对象
        │   │   ├── common/        通用响应、常量等
        │   │   ├── exception/     异常与全局处理
        │   │   ├── interceptor/   登录校验与限流
        │   │   └── util/          必要的工具方法
        │   └── resources/
        │       ├── application.yml
        │       └── mapper/        MyBatis Mapper XML
        └── test/java/com/flashbuy/ 登录、下单和事务回滚测试
```

## 打开与启动

在 IDEA 中打开 `backend/pom.xml`，作为 Maven 项目加载，运行 `FlashBuyApplication`。请保留 `frontend` 与 `backend` 的同级位置。

当前使用 JDK 8 和 Spring Boot 2.6.1，与原仓库版本保持一致，便于对照学习；并非选用最新版。系统要求见 [Spring Boot 2.6.1 官方文档](https://docs.spring.io/spring-boot/docs/2.6.1/reference/html/getting-started.html#getting-started.system-requirements)。不必为了搭建骨架先升级整个技术栈。

也可以在 `backend` 目录执行：

```powershell
mvn spring-boot:run
```

首次构建需要下载 Maven 依赖。若命令行 Java 路径有问题，可在当前 PowerShell 会话指定 JDK（按实际安装位置修改）：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk1.8.0_201'
mvn spring-boot:run
```

- 启动检查：`http://localhost:8081/api/health`，返回 `{"status":"UP"}`。
- 登录页预览：`http://localhost:8081/login/to_login`。
- 默认端口是 `8081`，避免与原项目常用的 `8080` 冲突。
- 当前已接入本机 `flashbuy` 数据库、Redis 和 RabbitMQ 发送端；MQ 默认连接本机 `5672`、vhost `flashbuy`。可用 `FLASHBUY_MQ_ENABLED=false` 关闭 MQ 功能。
- 数据源与 Mapper XML 扫描配置位于 `backend/src/main/resources/application.yml`，本机密码由自动导入的 `application-local.yml` 提供；该本机文件已被 Git 忽略，也可使用 `MYSQL_PASSWORD` 环境变量覆盖。
- 新检出项目时，将 `backend/src/main/resources/application-local.example.yml` 复制为同目录的 `application-local.yml`，填写自己的 MySQL 密码，并按 `backend/sql/README.md` 初始化数据库。
- 登录页已接入数据库校验，成功后显示“登录成功”；后端同步下单接口已实现，原前端购买流程仍待联调。
- 前端源码只保留在 `frontend`；Maven 会把页面和资源打进后端，无需手动复制第二份。

打包命令：

```powershell
mvn clean package
java -jar target/flashbuy-backend-0.0.1-SNAPSHOT.jar
```

## 建议手写顺序

商品学习库的初始化脚本及测试数据说明见 [backend/sql/README.md](backend/sql/README.md)，脚本位于 [backend/sql/init.sql](backend/sql/init.sql)。

1. 引入 MyBatis 和 MySQL 驱动，自己定义商品实体、Mapper、Service、Controller，先写通商品查询接口。
2. 实现登录，再引入 Redis 管理 token，编写拦截器。
3. 实现同步下单：条件扣库存、本地事务、数据库唯一约束。
4. 加入 Redis 缓存、库存预热与预扣。
5. 引入 RabbitMQ，编写异步下单、消费幂等、结果查询与失败处理。
6. 增加限流，并用并发请求验证库存、订单数量和重复提交。

商品接口采用 Controller、Service、Mapper 分层。`HealthController` 与 `WebConfig` 用于验证启动和预览页面，其他业务按任务逐步补充。

## 前端接口对接参考

原页面保留这些主要路径，等实现到对应阶段再逐步对接：

| 路径 | 用途 |
| --- | --- |
| `GET /goods/list` | 当前已实现的商品列表 JSON 接口 |
| `POST /login/do_login` | 登录 |
| `GET /user/me` | 根据 token Cookie 查询当前用户 |
| `POST /login/logout` | 撤销当前 token 并清除 Cookie，支持重复退出 |
| `POST /miaosha/do_miaosha` | 当前同步秒杀下单，JSON 请求传 `goodsId`，成功返回订单 ID |
| `GET /goods/to_list` | 商品列表模板及模型数据 |
| `GET /goods/detail/{goodsId}` | 商品详情数据 |
| `GET /miaosha/verifyCode` | 秒杀验证码 |
| `GET /miaosha/path` | 获取秒杀路径 |
| `POST /miaosha/{path}/do_miaosha` | 提交秒杀 |
| `GET /miaosha/result` | 查询秒杀结果 |
| `GET /order/detail/{orderId}` | 已实现，仅查询当前用户自己的订单详情，名称与成交价取订单快照 |
| `POST /order/cancel/{orderId}` | 已实现，取消本人待支付订单并恢复库存，重复取消幂等成功 |
| `GET /order/list?page=1&size=10` | 已实现，分页查询本人所有状态的订单，每页最多50条 |

接口参数与响应结构以原页面对应 AJAX 代码为对照；原页面对错误信息存在 `message`、`msg` 的不同用法，联调时再统一。
