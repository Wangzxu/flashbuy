"""FlashBuy 第一版本机压测：真实 HTTP / MySQL / Redis，隔离测试数据。"""
import argparse
import concurrent.futures
import csv
import hashlib
import http.client
import json
import math
import os
from pathlib import Path
import platform
import queue
import re
import socket
import subprocess
import sys
import threading
import time
from collections import Counter
from datetime import datetime, timedelta, timezone
from http.cookies import SimpleCookie

try:
    import psutil
except ImportError:
    psutil = None


BACKEND = Path(__file__).resolve().parents[1]
CREATE_NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)


def available_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


def percentile(values, percent):
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(ordered) * percent / 100) - 1)]


class Runner:
    def __init__(self, args):
        self.args = args
        self.run_id = datetime.now(timezone(timedelta(hours=8))).strftime("%Y%m%d_%H%M%S")
        self.database = "flashbuy_loadtest_" + self.run_id
        self.output = BACKEND / "target" / "loadtest" / self.run_id
        self.output.mkdir(parents=True, exist_ok=False)
        self.app_port, self.redis_port = available_port(), available_port()
        while self.redis_port == self.app_port:
            self.redis_port = available_port()
        self.processes, self.files, self.rows, self.cases = [], [], [], []
        self.tokens = {}
        self.mysql_before = {}
        self.resource_stop = threading.Event()
        self.resource_samples = []

    def mysql(self, sql, database=False):
        args = [self.args.mysql_exe, "--no-defaults", "--connect-timeout=5", "--protocol=TCP",
                "--host=127.0.0.1", "--port=3306", "--user=" + self.args.mysql_user,
                "--batch", "--raw", "--skip-column-names", "--default-character-set=utf8mb4"]
        if database:
            args.append(self.database)
        result = subprocess.run(args, input=sql, encoding="utf-8", capture_output=True,
                                timeout=30, creationflags=CREATE_NO_WINDOW)
        if result.returncode:
            raise RuntimeError("MySQL 操作失败：" + result.stderr.strip())
        return result.stdout.strip()

    def progress(self, message):
        print(message, flush=True)
        (self.output / "progress.json").write_text(json.dumps({
            "message": message, "database": self.database, "completed_cases": len(self.cases)
        }, ensure_ascii=False, indent=2), encoding="utf-8")

    def initialize_database(self):
        if not re.fullmatch(r"flashbuy_loadtest_\d{8}_\d{6}", self.database):
            raise ValueError("测试库名称不合法")
        exists = self.mysql("SELECT SCHEMA_NAME FROM information_schema.SCHEMATA "
                            "WHERE SCHEMA_NAME = '" + self.database + "';")
        if exists:
            raise RuntimeError("测试库已存在，停止执行以免改动已有数据")
        statements = ["CREATE DATABASE `" + self.database + "` CHARACTER SET utf8mb4 "
                      "COLLATE utf8mb4_unicode_ci;", "USE `" + self.database + "`; "]
        for filename, tables in [("init.sql", ["goods", "miaosha_goods"]),
                                 ("login.sql", ["miaosha_user"]),
                                 ("order.sql", ["order_info", "miaosha_order", "order_cancel_stock_task",
                                                "seckill_stock_sync_task"]),
                                 ("mq.sql", ["seckill_request", "seckill_message_outbox"])]:
            source = (BACKEND / "sql" / filename).read_text(encoding="utf-8")
            for table in tables:
                match = re.search(r"CREATE TABLE IF NOT EXISTS `" + table + r"`\s*\([\s\S]*?;", source)
                if not match:
                    raise ValueError("未找到表定义：" + table)
                statements.append(match.group())
        source = (BACKEND / "sql" / "login.sql").read_text(encoding="utf-8")
        password_hash = re.search(r"\$2a\$10\$[./A-Za-z0-9]{53}", source).group()
        values = ["(%d,'138%08d','%s','压测用户%d',1)" % (index, index, password_hash, index)
                  for index in range(1, self.args.users + 1)]
        for start in range(0, len(values), 1000):
            statements.append("INSERT INTO miaosha_user (id,mobile,password_hash,nickname,status) VALUES "
                              + ",".join(values[start:start + 1000]) + ";")
        self.mysql("\n".join(statements))
        self.progress("已创建独立测试库 " + self.database)

    def start(self, args, name, env=None):
        stdout = open(self.output / (name + ".log"), "w", encoding="utf-8")
        stderr = open(self.output / (name + "-error.log"), "w", encoding="utf-8")
        self.files.extend([stdout, stderr])
        process = subprocess.Popen(args, cwd=self.output, env=env, stdout=stdout, stderr=stderr,
                                   creationflags=CREATE_NO_WINDOW)
        self.processes.append(process)
        return process

    def request(self, method, path, token=None, body=None, connection=None):
        own = connection is None
        connection = connection or http.client.HTTPConnection("127.0.0.1", self.app_port, timeout=10)
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Cookie"] = "token=" + token
        try:
            connection.request(method, path, body=json.dumps(body) if body is not None else None,
                               headers=headers)
            response = connection.getresponse()
            payload = response.read()
            return response.status, json.loads(payload), response.getheader("Set-Cookie")
        finally:
            if own:
                connection.close()

    def start_services(self):
        config = self.output / "redis.conf"
        config.write_text('bind 127.0.0.1\nport %d\nprotected-mode yes\nsave ""\nappendonly no\n'
                          % self.redis_port, encoding="ascii")
        redis = self.start([self.args.redis_exe, str(config)], "redis")
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            if redis.poll() is not None:
                raise RuntimeError("临时 Redis 启动失败，见 Redis 日志")
            try:
                with socket.create_connection(("127.0.0.1", self.redis_port), timeout=0.2):
                    break
            except OSError:
                time.sleep(0.1)
        else:
            raise RuntimeError("等待临时 Redis 超时")
        env = os.environ.copy()
        env.update({"MYSQL_URL": "jdbc:mysql://127.0.0.1:3306/" + self.database
                    + "?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai"
                      "&useSSL=false&allowPublicKeyRetrieval=true",
                    "MYSQL_USERNAME": self.args.mysql_user,
                    "MYSQL_PASSWORD": os.environ["MYSQL_PWD"],
                    "REDIS_HOST": "127.0.0.1", "REDIS_PORT": str(self.redis_port),
                    "REDIS_PASSWORD": "", "REDIS_DATABASE": "0",
                    "FLASHBUY_MQ_ENABLED": "false"})
        self.app = self.start([self.args.java_exe, "-Xms256m", "-Xmx512m", "-jar", str(self.jar),
                               "--server.address=127.0.0.1", "--server.port=" + str(self.app_port)],
                              "application", env)
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            if self.app.poll() is not None:
                raise RuntimeError("测试应用启动失败，见应用日志")
            try:
                if self.request("GET", "/api/health")[0] == 200:
                    self.progress("测试应用和临时 Redis 已启动，开始准备真实登录 Cookie")
                    return
            except (OSError, ValueError, http.client.HTTPException):
                pass
            time.sleep(0.2)
        raise RuntimeError("等待应用启动超时")

    def login(self, index):
        status, body, header = self.request("POST", "/login/do_login", body={
            "mobile": "138%08d" % index, "password": "Test123456"})
        cookies = SimpleCookie()
        if header:
            cookies.load(header)
        if status != 200 or body.get("code") != 0 or "token" not in cookies:
            raise RuntimeError("压测用户登录失败：用户%d HTTP%d" % (index, status))
        return index, cookies["token"].value

    def seed_goods(self, goods_id, stock):
        # goods_id 和 stock 只由本地测试计划生成，不接收网络输入。
        self.mysql("SET time_zone = '+08:00'; "
                   "INSERT INTO goods (id,goods_name,goods_title,goods_img,goods_detail,goods_price,goods_stock) "
                   "VALUES (%d,'压测商品%d','并发验证','/img/mi6.png','隔离压测数据',29.99,10000); "
                   "INSERT INTO miaosha_goods (goods_id,miaosha_price,stock_count,start_date,end_date) "
                   "VALUES (%d,19.90,%d,DATE_SUB(NOW(),INTERVAL 1 HOUR),DATE_ADD(NOW(),INTERVAL 1 DAY));"
                   % (goods_id, goods_id, goods_id, stock), database=True)
        # 仅准备本轮新建商品的Redis夹具，尚无订单；不修改业务缓存，也不计入测量。
        snapshot = self.mysql("SET time_zone = '+08:00'; SELECT stock_count, "
                              "CAST(UNIX_TIMESTAMP(start_date)*1000 AS UNSIGNED), "
                              "CAST(UNIX_TIMESTAMP(end_date)*1000 AS UNSIGNED) "
                              "FROM miaosha_goods WHERE goods_id = %d;" % goods_id, database=True)
        remaining, start_at, end_at = snapshot.split("\t")
        prefix = "flashbuy:seckill:{%d}:" % goods_id
        keys = [prefix + suffix for suffix in ("stock", "activity", "reservations")]
        claim = (BACKEND / "src/main/resources/lua/seckill-warmup-claim.lua").read_text(encoding="utf-8")
        if self.redis_commands(["EVAL", claim, "3"] + keys)[0] != 1:
            raise RuntimeError("本轮商品Redis已存在，禁止覆盖")
        self.redis_commands(["SET", keys[0], remaining],
                            ["HMSET", keys[1], "startAt", start_at, "endAt", end_at],
                            ["HSET", keys[2], "_init", "1"],
                            ["HSET", keys[1], "ready", "1"])

    def redis_commands(self, *commands):
        """仅连接本脚本启动的隔离Redis，逐条确认成功后再发送下一条命令。"""
        def read_reply(stream):
            line = stream.readline()
            if not line or not line.endswith(b"\r\n"):
                raise RuntimeError("测试Redis响应不完整")
            kind, value = line[:1], line[1:-2]
            if kind == b"-":
                raise RuntimeError("测试Redis操作失败：" + value.decode("utf-8"))
            if kind == b"+":
                return value.decode("utf-8")
            if kind == b":":
                return int(value)
            if kind == b"$":
                length = int(value)
                if length == -1:
                    return None
                payload = stream.read(length)
                if len(payload) != length or stream.read(2) != b"\r\n":
                    raise RuntimeError("测试Redis字符串响应不完整")
                return payload.decode("utf-8")
            if kind == b"*":
                return [read_reply(stream) for _ in range(int(value))]
            raise RuntimeError("未知的测试Redis响应类型")

        results = []
        with socket.create_connection(("127.0.0.1", self.redis_port), timeout=5) as client:
            with client.makefile("rb") as stream:
                for command in commands:
                    pieces = [str(piece).encode("utf-8") for piece in command]
                    encoded = b"*%d\r\n" % len(pieces) + b"".join(
                        b"$%d\r\n" % len(piece) + piece + b"\r\n" for piece in pieces)
                    client.sendall(encoded)
                    results.append(read_reply(stream))
        return results

    def database_check(self, goods_id, initial_stock, expected_orders):
        sql = """
SELECT stock_count FROM miaosha_goods WHERE goods_id = {g};
SELECT COUNT(*) FROM order_info WHERE goods_id = {g};
SELECT COUNT(*) FROM miaosha_order WHERE goods_id = {g};
SELECT COUNT(*) FROM (SELECT user_id FROM miaosha_order WHERE goods_id = {g}
 GROUP BY user_id HAVING COUNT(*) > 1) AS duplicates;
SELECT COUNT(*) FROM order_info o LEFT JOIN miaosha_order m ON m.order_id = o.id
 WHERE o.goods_id = {g} AND m.id IS NULL;
SELECT COUNT(*) FROM miaosha_order m JOIN order_info o ON o.id = m.order_id
 WHERE m.goods_id = {g} AND (m.user_id <> o.user_id OR m.goods_id <> o.goods_id);
SELECT COUNT(*) FROM order_info WHERE goods_id = {g}
 AND (goods_count <> 1 OR goods_price <> 19.90 OR status <> 0);
""".format(g=goods_id)
        values = list(map(int, self.mysql(sql, database=True).splitlines()))
        stock, orders, purchases, duplicates, orphans, mismatches, invalid_snapshots = values
        prefix = "flashbuy:seckill:{%d}:" % goods_id
        redis_stock, reservation_values = self.redis_commands(
            ["GET", prefix + "stock"], ["HGETALL", prefix + "reservations"])
        reservations = dict(zip(reservation_values[::2], reservation_values[1::2]))
        pending = sum(value == "PENDING" for key, value in reservations.items() if key.startswith("state:"))
        confirmed = sum(value == "CONFIRMED" for key, value in reservations.items() if key.startswith("state:"))
        return {"remaining_stock": stock, "redis_stock": int(redis_stock),
                "pending_reservations": pending, "confirmed_reservations": confirmed,
                "orders": orders, "purchases": purchases,
                "duplicate_user_groups": duplicates, "orphan_orders": orphans,
                "mismatched_links": mismatches, "invalid_snapshots": invalid_snapshots,
                "passed": stock == int(redis_stock) and pending == 0 and confirmed == expected_orders
                and stock == initial_stock - expected_orders and orders == expected_orders
                and purchases == expected_orders and duplicates == orphans == mismatches == invalid_snapshots == 0}

    def load(self, name, goods_id, users, concurrency, stock, expected_orders, measured=True,
             duration_seconds=None, abort_event=None):
        self.seed_goods(goods_id, stock)
        work = queue.Queue()
        for user_id in users:
            work.put(user_id)
        barrier = threading.Barrier(concurrency + 1)
        active = 0
        peak = 0
        active_lock = threading.Lock()
        self.current_load_completed = 0
        self.current_load_system_errors = 0

        def worker():
            nonlocal active, peak
            connection = http.client.HTTPConnection("127.0.0.1", self.app_port, timeout=10)
            rows = []
            barrier.wait(timeout=20)
            try:
                while True:
                    if duration_seconds is not None and time.perf_counter() >= deadline:
                        break
                    if abort_event is not None and abort_event.is_set():
                        break
                    try:
                        user_id = work.get_nowait()
                    except queue.Empty:
                        break
                    with active_lock:
                        active += 1
                        peak = max(peak, active)
                    start = time.perf_counter()
                    status, body, error = 0, {}, ""
                    try:
                        status, body, _ = self.request("POST", "/miaosha/do_miaosha",
                            self.tokens[user_id], {"goodsId": goods_id}, connection)
                    except (OSError, ValueError, http.client.HTTPException) as failure:
                        error = type(failure).__name__
                        connection.close()
                    elapsed = (time.perf_counter() - start) * 1000
                    with active_lock:
                        active -= 1
                        self.current_load_completed += 1
                        self.current_load_system_errors += int(status == 0 or status >= 500)
                    rows.append({"case": name, "goods_id": goods_id, "user_id": user_id,
                        "http_status": status, "business_code": body.get("code"),
                        "latency_ms": round(elapsed, 3), "order_id": (body.get("data") or {}).get("orderId"),
                        "error": error,
                        "started_offset_ms": round((start - started) * 1000, 3),
                        "finished_offset_ms": round((start - started) * 1000 + elapsed, 3)})
            finally:
                connection.close()
            return rows

        with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
            futures = [pool.submit(worker) for _ in range(concurrency)]
            started = time.perf_counter()
            deadline = started + duration_seconds if duration_seconds is not None else float("inf")
            barrier.wait(timeout=20)
            rows = [row for future in futures for row in future.result()]
            duration = time.perf_counter() - started
        latencies = [row["latency_ms"] for row in rows]
        if not rows:
            raise RuntimeError("本轮没有发出请求，检查资源保护状态")
        codes = Counter(str(row["business_code"]) for row in rows)
        http_codes = Counter(str(row["http_status"]) for row in rows)
        successes = sum(row["http_status"] == 200 and row["business_code"] == 0 for row in rows)
        system_errors = sum(row["http_status"] == 0 or row["http_status"] >= 500 for row in rows)
        unexpected = sum((row["http_status"], row["business_code"]) not in
                         {(200, 0), (400, 40008), (400, 40009)} for row in rows)
        expected_orders = len(rows) if expected_orders is None else expected_orders
        db = self.database_check(goods_id, stock, expected_orders)
        success_rows = [row for row in rows if row["http_status"] == 200 and row["business_code"] == 0]
        detail_verified = False
        if success_rows:
            sample = success_rows[0]
            status, body, _ = self.request("GET", "/order/detail/" + str(sample["order_id"]),
                                           self.tokens[sample["user_id"]])
            detail_verified = (status == 200 and body.get("code") == 0
                and (body.get("data") or {}).get("orderId") == sample["order_id"])
        result = {"name": name, "goods_id": goods_id, "concurrency": concurrency,
            "peak_in_flight": peak, "requests": len(rows), "seconds": round(duration, 4),
            "rps": round(len(rows) / duration, 2), "successful_order_tps": round(successes / duration, 2),
            "successes": successes, "business_codes": dict(codes), "http_statuses": dict(http_codes),
            "system_errors": system_errors, "system_error_rate": system_errors / len(rows),
            "unexpected_responses": unexpected, "mean_ms": round(sum(latencies) / len(rows), 3),
            "p95_ms": percentile(latencies, 95), "p99_ms": percentile(latencies, 99),
            "max_ms": max(latencies), "database": db, "detail_verified": detail_verified,
            "passed": db["passed"] and successes == expected_orders and unexpected == 0
                      and system_errors == 0 and detail_verified}
        if duration_seconds is not None:
            result.update({"target_seconds": duration_seconds,
                           "data_budget_exhausted": len(rows) == len(users),
                           "aborted": abort_event is not None and abort_event.is_set()})
            result["passed"] = (result["passed"] and duration >= duration_seconds
                                and not result["data_budget_exhausted"] and not result["aborted"])
        if measured:
            self.rows.extend(rows)
            self.cases.append(result)
        self.progress("%s：请求%d，成功%d，系统错误%d，RPS %.2f，数据库核对%s"
                      % (name, len(rows), successes, system_errors, result["rps"], db["passed"]))
        return result

    def mysql_counters(self):
        rows = self.mysql("SHOW GLOBAL STATUS WHERE Variable_name IN "
                          "('Threads_connected','Threads_running','Max_used_connections',"
                          "'Innodb_row_lock_waits','Innodb_row_lock_time','Innodb_deadlocks');")
        return dict(line.split("\t", 1) for line in rows.splitlines())

    def sample_resources(self):
        if psutil is None:
            return
        process = psutil.Process(self.app.pid)
        while not self.resource_stop.is_set():
            try:
                self.resource_samples.append({"seconds": time.perf_counter(),
                    "rss_bytes": process.memory_info().rss,
                    "cpu_seconds": sum(process.cpu_times()[:2])})
            except psutil.Error:
                return
            self.resource_stop.wait(0.1)

    def save_report(self, failure=None):
        metadata = {"run_id": self.run_id, "database": self.database,
            "app_port": self.app_port, "redis_port": self.redis_port,
            "os": platform.platform(), "cpu": platform.processor(), "logical_cpus": os.cpu_count(),
            "python": platform.python_version(), "java_options": "-Xms256m -Xmx512m",
            "jar_sha256": hashlib.sha256(self.jar.read_bytes()).hexdigest(),
            "users": self.args.users, "mysql_before": self.mysql_before,
            "mysql_after": self.mysql_counters(), "mysql_environment": self.mysql_environment,
            "git_head": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=BACKEND,
                text=True, creationflags=CREATE_NO_WINDOW).strip(),
            "source_has_uncommitted_changes": bool(subprocess.check_output(
                ["git", "status", "--porcelain"], cwd=BACKEND, text=True, creationflags=CREATE_NO_WINDOW)),
            "failure": failure, "cases": self.cases, "passed": bool(self.cases)
                and all(case["passed"] for case in self.cases) and failure is None}
        if self.resource_samples:
            first, last = self.resource_samples[0], self.resource_samples[-1]
            metadata["application_resources"] = {
                "peak_rss_mb": round(max(row["rss_bytes"] for row in self.resource_samples) / 1024 ** 2, 2),
                "cpu_seconds": round(last["cpu_seconds"] - first["cpu_seconds"], 3),
                "sample_window_seconds": round(last["seconds"] - first["seconds"], 3)}
        (self.output / "results.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2),
                                                encoding="utf-8")
        if self.rows:
            with open(self.output / "requests.csv", "w", newline="", encoding="utf-8-sig") as stream:
                writer = csv.DictWriter(stream, fieldnames=list(self.rows[0]))
                writer.writeheader()
                writer.writerows(self.rows)
        reports = BACKEND / "loadtest" / "reports"
        reports.mkdir(exist_ok=True)
        lines = ["# Redis预扣同步下单压测 " + self.run_id, "", "- 测试库：`" + self.database + "`，保留供核对。",
            "- 实际链路：HTTP → Redis Cookie 鉴权 → Lua预扣 → MySQL事务 → Redis确认。",
            "- 环境：" + metadata["os"] + "；逻辑 CPU：" + str(metadata["logical_cpus"]) + "。",
            "- MySQL：`" + self.mysql_environment + "`（版本 / 隔离级别 / 锁等待超时）。",
            "- Java 堆：`-Xms256m -Xmx512m`；应用、Redis、MySQL 和发压端位于同一台机器。",
            "- 受测代码基于 `" + metadata["git_head"][:7] + "`，包含工作区未提交的改动；JAR SHA256：`"
                + metadata["jar_sha256"] + "`。",
            "- 登录和预热不计入测量；数据库核对和详情抽查也不计入各轮请求耗时。",
            "- 请求超时 10 秒；每个工作线程复用 HTTP 连接，无客户端重试，无思考时间。",
            "- 统计为每轮请求从发送到完整响应的客户端耗时；RPS 为完成请求数 / 本轮墙钟耗时。",
            "- 使用最近秩计算 P95/P99；小样本百分位数仅供定位问题。", "",
            "| 场景 | 并发 | 请求 | 下单成功 | RPS | 成功下单TPS | P95 ms | P99 ms | 系统错误 | 数据核对 |",
            "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |"]
        for case in self.cases:
            lines.append("| {name} | {concurrency} | {requests} | {successes} | {rps} | "
                "{successful_order_tps} | {p95_ms} | {p99_ms} | {system_errors} | {check} |".format(
                    **case, check="通过" if case["database"]["passed"] else "失败"))
        lines.extend(["", "## 正确性和响应分类", "",
            "每轮检查MySQL与Redis库存一致、库存 = 初始库存 - 预期成功数、无PENDING预占、确认数与订单数一致，以及两张订单表、重复购买、孤立订单、关联、订单快照和详情查询。",
            "系统错误为超时/传输错误或 HTTP 5xx；业务拒绝为 HTTP 400 的 40008（售罄）、40009（重复购买）。",
            "下表列出每轮实际业务码计数；任何其他响应也计入验收失败。", ""])
        for case in self.cases:
            lines.append("- " + case["name"] + "：`" + json.dumps(case["business_codes"], ensure_ascii=False)
                         + "`；整轮验收：" + str(case["passed"]) + "。")
        lines.extend(["", "## 资源与数据库计数", "",
            "应用资源：`" + json.dumps(metadata.get("application_resources", {}), ensure_ascii=False) + "`。",
            "MySQL 全局计数（可能包含同机其他业务，不能直接等同本轮负载）：", "",
            "- 前：`" + json.dumps(metadata["mysql_before"], ensure_ascii=False) + "`",
            "- 后：`" + json.dumps(metadata["mysql_after"], ensure_ascii=False) + "`", "",
            "## 结论范围", "",
            "本轮验收：**" + ("通过" if metadata["passed"] else "未通过") + "**。",
            "这是有限请求的本机突发/短批次基线，不是持续容量、最大 QPS、生产环境性能或长时间稳定性结论。",
            "并发 5/10/20 的写入基线各使用全新的商品和足量库存，每个用户仅提交一次，用于观察真实成功下单开销。",
            "使用Redis预扣和确认，未使用MQ；本轮没有取消订单、故障注入、长时间运行或大量连接测试。",
            "临时应用和 Redis 在脚本退出时关闭，原业务库不参与测试；测试库保留，不自动删除。", "",
            "原始结果：[results.json](../../target/loadtest/" + self.run_id + "/results.json)，"
            "[requests.csv](../../target/loadtest/" + self.run_id + "/requests.csv)。"])
        if failure:
            lines.extend(["", "执行异常：`" + failure + "`。"])
        report = reports / (self.run_id + ".md")
        report.write_text("\n".join(lines) + "\n", encoding="utf-8")
        self.progress("报告已生成：" + str(report) + "；整体通过=" + str(metadata["passed"]))
        return metadata["passed"]

    def run(self):
        self.jar = BACKEND / "target" / "flashbuy-backend-0.0.1-SNAPSHOT.jar"
        if not self.jar.exists() or not os.environ.get("MYSQL_PWD"):
            raise RuntimeError("请先构建 JAR，并用 MYSQL_PWD 环境变量提供本机 MySQL 密码")
        latest_source = max(path.stat().st_mtime for path in (BACKEND / "src" / "main").rglob("*")
                            if path.is_file())
        if latest_source > self.jar.stat().st_mtime:
            raise RuntimeError("应用源码比 JAR 新，请先重新构建")
        self.mysql_environment = self.mysql("SELECT VERSION(), @@transaction_isolation, @@innodb_lock_wait_timeout;")
        self.initialize_database()
        failure = None
        sampler = None
        try:
            self.start_services()
            with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
                self.tokens = dict(pool.map(self.login, range(1, self.args.users + 1)))
            self.progress("%d 个用户已完成真实登录；开始预热" % len(self.tokens))
            warmup = self.load("预热", 1, list(range(1, 21)), 4, 20, 20, measured=False)
            if not warmup["passed"]:
                raise RuntimeError("预热失败，停止正式压测")
            self.mysql_before = self.mysql_counters()
            sampler = threading.Thread(target=self.sample_resources, daemon=True)
            sampler.start()
            goods_id = 2
            for index in range(1, self.args.rounds + 1):
                self.load("多人抢购-%d" % index, goods_id, list(range(1, 21)), 20, 5, 5)
                goods_id += 1
            for index in range(1, self.args.rounds + 1):
                self.load("同人重复-%d" % index, goods_id, [1] * 20, 20, 5, 1)
                goods_id += 1
            for concurrency in (5, 10, 20):
                self.load("成功下单基线-C%d" % concurrency, goods_id,
                          list(range(1, self.args.users + 1)), concurrency,
                          self.args.users, self.args.users)
                goods_id += 1
        except Exception as error:
            failure = type(error).__name__ + ": " + str(error)
        finally:
            self.resource_stop.set()
            if sampler:
                sampler.join(timeout=2)
            try:
                passed = self.save_report(failure)
            finally:
                for process in reversed(self.processes):
                    if process.poll() is None:
                        process.terminate()
                        try:
                            process.wait(timeout=5)
                        except subprocess.TimeoutExpired:
                            process.kill()
                            process.wait(timeout=5)
                for stream in self.files:
                    stream.close()
        return passed


def main():
    # 保证 Windows 管道输出也使用 UTF-8，中文报告文件始终显式使用 UTF-8。
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mysql-exe", default="C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe")
    parser.add_argument("--mysql-user", default="root")
    parser.add_argument("--java-exe", default="C:/Program Files/Java/jdk1.8.0_201/bin/java.exe")
    parser.add_argument("--redis-exe", default="D:/Redis/redis-server.exe")
    parser.add_argument("--users", type=int, default=200)
    parser.add_argument("--rounds", type=int, default=5)
    args = parser.parse_args()
    if not 20 <= args.users <= 1000 or not 1 <= args.rounds <= 20:
        parser.error("users 必须在20到1000之间，rounds 必须在1到20之间")
    return 0 if Runner(args).run() else 1


if __name__ == "__main__":
    raise SystemExit(main())
