# 第一版秒杀压测

`run.py` 在本机启动临时应用和不落盘的 Redis，通过真实 HTTP 登录获得 Cookie，
随后对Redis预扣、MySQL同步下单、Redis确认链路压测。每次创建新的 `flashbuy_loadtest_年月日_时分秒` 测试库，
从项目 SQL 提取真实表结构，不清空原业务库或已有数据库。

需要 Python 3.9+、MySQL 命令行、JDK 8、Redis 可执行文件以及已构建的后端 JAR。
这些脚本验证同步下单阶段，启动临时应用时显式设置 `FLASHBUY_MQ_ENABLED=false`，不连接本机业务 RabbitMQ。
脚本使用 Python 标准库；安装了 `psutil` 时会额外采样应用内存和 CPU 时间。
工具路径可通过 `--mysql-exe`、`--java-exe`、`--redis-exe` 调整。

在 `flashbuy` 根目录运行（MySQL 密码仅通过当前进程环境变量提供）：

```powershell
$env:MYSQL_PWD = '填写自己的本地数据库密码'
python backend/loadtest/run.py
Remove-Item Env:MYSQL_PWD
```

正式压测前，200 个隔离测试用户通过登录接口取得会话，并完成一轮预热。
登录、建数据、预热、数据库核对和订单详情抽查不计入各轮请求耗时。
每轮新建商品后，脚本从数据库时间和库存建立隔离Redis夹具，采用相同的初始化认领Lua，
没有历史订单且未开始发流才发布ready；这属于测试准备，不代替Java预热Service的集成测试。
现已检查MySQL/Redis库存相等、无遗留PENDING以及确认请求数和订单数一致，
并为取消同步任务创建表。原2026-12-14报告仍是没有Redis预扣的历史版本，不修改其结果。

默认负载：

1. 20 个不同用户抢 5 件库存，执行 5 轮，每轮使用新商品，预期每轮成功 5 单。
2. 同一用户同时提交 20 次，执行 5 轮，每轮新商品、库存 5 件，预期每轮成功 1 单。
3. 并发 5、10、20，各执行 200 次有足够库存的下单，每个用户对该商品仅请求一次。

脚本输出每轮 RPS、成功下单 TPS、平均/P95/P99/最大延迟、HTTP 状态、业务码、系统错误率、
峰值处理中请求数，并核对库存、两张订单表、重复购买、孤立订单、关联和成交价。
40008（售罄）和40009（重复购买）按正常业务拒绝统计；5xx和传输异常按系统错误统计。

摘要报告保存在 `reports/`，逐请求 CSV、JSON 和日志保存在 Git 忽略的
`../target/loadtest/<run_id>/`。Token 只保存在内存，结果文件不记录 Cookie 或数据库密码。
脚本结束时关闭本次启动的应用和 Redis；测试库保留，便于自行核对。

这版用于正确性和短批次基线观察，不代表持续容量或最大 QPS。
发压器与应用、数据库同机，结果受本机负载、JIT、数据库连接池和客户端线程调度影响。

## 50/100并发持续测试

```powershell
$env:MYSQL_PWD = '填写自己的本地数据库密码'
python backend/loadtest/sustained.py --concurrency 50,100 --duration 30
Remove-Item Env:MYSQL_PWD
```

该模式需要 `psutil`，默认创建60000个隔离测试用户和预置Redis会话，
抽查鉴权，并让一个账号通过真实登录接口获取Cookie。登录和准备数据不参与性能统计。
每档固定一个热点商品，每次请求使用不同用户，避免业务拒绝掩盖有效写入成本。
持续发起请求30秒后等待在途请求完成；库存足够，预期所有测量请求均成功下单。
如果60000个请求预算提前耗尽，本档会标记未通过，不作为完整时长的结果。

50并发正常完成、无系统错误、P99低于1秒且资源有余量，才进入100并发。
每0.2秒采样，空闲内存连续约1秒低于1.5GB、主机CPU连续约5秒达到95%，
或至少100次响应后系统错误率超过1%，停止发起新请求并保存报告。
这些是本机压测保护和加压规则，不是接口产品SLA。

报告名以 `-sustained.md` 结尾；JSON包含逐秒完成数、资源采样和数据库核对结果。

## 取消库存与重启验证

使用相同的工具路径参数与MYSQL_PWD环境变量运行`python backend/loadtest/cancel.py`。
脚本创建新测试库和临时Redis，验证20并发取消、20并发混合下单取消、限购保留、
缓存未就绪时取消任务落库，以及真实停止/重启本脚本应用后的定时恢复。
它不输出TPS，不使用原业务库；摘要为`reports/*-cancel.md`，原始数据为
`target/loadtest/<run_id>/cancel-results.json`。临时进程结束后关闭，测试库保留。

本次实现、实测结果和目前未完成的故障场景，见
[取消库存同步与历史压测对照](reports/20261217-cancel-stock-comparison.md)。

## 少库存与重复提交的大批次对照

`contention.py`对比接入Redis预扣前的历史版本和当前版本，两者均保留Redis登录鉴权。
历史版本从提交`9086dd9`单独导出、构建到`target/contention-baseline-9086dd9/`，不切换工作区或覆盖当前JAR。
在本机已准备好两个JAR后运行：

```powershell
$env:MYSQL_PWD = '填写自己的本地数据库密码'
python backend/loadtest/contention.py --baseline-jar backend/target/contention-baseline-9086dd9/source/backend/target/flashbuy-backend-0.0.1-SNAPSHOT.jar --concurrency 50,100,200 --requests 10000 --rounds 2
Remove-Item Env:MYSQL_PWD
```

每版每轮独立建库并启动临时Redis，先执行有效下单和拒绝路径预热。
正式负载包含1万个不同用户抢5件、同一个用户提交1万次，每档库存和商品全新。
两轮顺序交叉为MySQL→Redis、Redis→MySQL；并发50/100/200，总计计划24万正式请求。
通过psutil按0.2秒采样可用内存和CPU，沿用1.5GB内存、95%CPU持续占用、1%系统错误率的保护线。
未通过验收或单档P99达到1秒时不再提高该版本并发。异常、停止原因和未完成场景仍写入报告。

报告区分请求QPS、成功订单TPS和拒绝请求延迟；按performance_schema中本轮独立schema统计SELECT/UPDATE/INSERT及扫描行数。
资源、MySQL全局行锁计数和逐请求CSV保存在`target/loadtest/`；摘要为`reports/*-contention.md`。
这是有限请求的闭环对照，QPS主要来自业务拒绝，不代表有效订单写入能力或生产环境最大容量。

本机24万请求的实际结果见[大批次少库存与重复提交对照](reports/20261217_190610-contention.md)。

## 下单库存任务恢复验证

使用同样的MYSQL_PWD环境变量执行`python backend/loadtest/stock_retry.py`。
脚本在全新隔离库中构造已确定提交/回滚的两类任务，模拟缓存未就绪，
真实重启应用后检查定时任务恢复及重复回放幂等。它不测试吞吐或自动超时释放。
报告为`reports/*-stock-retry.md`，临时进程结束后关闭。

前述12月17日18～19时的性能报告对应各自记录的JAR哈希，早于confirm/release持久任务接入；
本次新增数据库任务写入后尚未重新测量吞吐，不能将历史QPS直接当作最新代码的实测值。
