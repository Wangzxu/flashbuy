"""持续有效下单压测：固定热点商品，逐级发压，包含资源保护。"""
import argparse
from collections import Counter
import csv
import hashlib
import json
import os
import platform
import socket
import sys
import threading
import time
import uuid

from run import BACKEND, Runner, psutil


class SustainedRunner(Runner):
    def prepare_sessions(self):
        # 仅向本次启动、无持久化的隔离 Redis 写测试会话；HTTP 请求仍执行真实鉴权。
        self.tokens = {user_id: uuid.uuid4().hex for user_id in range(1, self.args.users + 1)}
        with socket.create_connection(("127.0.0.1", self.redis_port), timeout=10) as client:
            client.settimeout(20)
            replies = client.makefile("rb")
            try:
                for first in range(1, self.args.users + 1, 1000):
                    commands = []
                    end = min(first + 1000, self.args.users + 1)
                    for user_id in range(first, end):
                        pieces = ["SET", "flashbuy:login:" + self.tokens[user_id], str(user_id), "EX", "1800"]
                        command = "*5\r\n" + "".join("$%d\r\n%s\r\n" % (len(piece), piece)
                                                       for piece in pieces)
                        commands.append(command.encode("ascii"))
                    client.sendall(b"".join(commands))
                    for _ in range(first, end):
                        if replies.readline() != b"+OK\r\n":
                            raise RuntimeError("预置测试会话失败")
            finally:
                replies.close()
        # 一个账号走真实登录，其余预置会话抽查用户信息，登录准备不计入压测。
        user_id, token = self.login(1)
        self.tokens[user_id] = token
        for user_id in (1, self.args.users // 2, self.args.users):
            status, body, _ = self.request("GET", "/user/me", self.tokens[user_id])
            if status != 200 or body.get("code") != 0 or body.get("data", {}).get("id") != user_id:
                raise RuntimeError("测试会话鉴权抽查失败")
        self.progress("已准备%d个不同用户及登录态，真实 HTTP 鉴权抽查通过" % len(self.tokens))

    def monitor(self, name, stop, abort, samples, reasons):
        process = psutil.Process(self.app.pid)
        driver = psutil.Process()
        started = time.perf_counter()
        low_memory_count = high_cpu_count = 0
        last_message = started
        psutil.cpu_percent(interval=None)
        while not stop.wait(0.2):
            now = time.perf_counter()
            memory = psutil.virtual_memory()
            cpu = psutil.cpu_percent(interval=None)
            try:
                samples.append({"elapsed_seconds": round(now - started, 3),
                    "available_memory_gb": round(memory.available / 1024 ** 3, 3),
                    "host_cpu_percent": cpu, "app_rss_mb": round(process.memory_info().rss / 1024 ** 2, 2),
                    "driver_rss_mb": round(driver.memory_info().rss / 1024 ** 2, 2)})
            except psutil.Error:
                reasons.append("测试进程退出或无法采样")
                abort.set()
                return
            low_memory_count = low_memory_count + 1 if memory.available < self.args.min_free_gb * 1024 ** 3 else 0
            high_cpu_count = high_cpu_count + 1 if cpu >= 95 else 0
            reason = None
            if low_memory_count >= 5:
                reason = "可用内存连续约1秒低于%.1fGB" % self.args.min_free_gb
            elif high_cpu_count >= 25:
                reason = "主机CPU连续约5秒达到95%"
            elif self.current_load_completed >= 100 and self.current_load_system_errors / self.current_load_completed > 0.01:
                reason = "至少100次响应后系统错误率超过1%"
            if reason:
                reasons.append(reason)
                abort.set()
                self.progress(name + " 触发保护：" + reason)
                return
            if now - last_message >= 5:
                self.progress("%s：已完成%d请求，可用内存%.2fGB，主机CPU %.1f%%"
                              % (name, self.current_load_completed, memory.available / 1024 ** 3, cpu))
                last_message = now

    def stage(self, concurrency, goods_id):
        available = psutil.virtual_memory().available / 1024 ** 3
        if available < self.args.min_free_gb:
            raise RuntimeError("开始本档前可用内存%.2fGB，低于保护线" % available)
        name = "持续下单-C%d" % concurrency
        stop, abort = threading.Event(), threading.Event()
        samples, reasons = [], []
        self.current_load_completed = self.current_load_system_errors = 0
        monitor = threading.Thread(target=self.monitor, args=(name, stop, abort, samples, reasons), daemon=True)
        monitor.start()
        before = self.mysql_counters()
        try:
            result = self.load(name, goods_id, list(range(1, self.args.users + 1)), concurrency,
                               self.args.users, None, duration_seconds=self.args.duration, abort_event=abort)
        finally:
            stop.set()
            monitor.join(timeout=3)
        result["protection_reasons"] = reasons
        result["mysql_before"] = before
        result["mysql_after"] = self.mysql_counters()
        result["resource_samples"] = samples
        result["min_available_memory_gb"] = min(row["available_memory_gb"] for row in samples) if samples else available
        result["peak_app_rss_mb"] = max(row["app_rss_mb"] for row in samples) if samples else None
        result["peak_host_cpu_percent"] = max(row["host_cpu_percent"] for row in samples) if samples else None
        counts = Counter(int(row["finished_offset_ms"] / 1000) for row in self.rows if row["case"] == name)
        result["completed_per_second"] = dict(sorted(counts.items()))
        # 只在正常完成、没有系统错误且P99未超过1秒时进入下一档；这是本轮加压门槛，不是产品SLA。
        result["eligible_for_next_stage"] = (result["passed"] and result["p99_ms"] < 1000
                                             and result["min_available_memory_gb"] >= self.args.min_free_gb)
        return result

    def report(self, failure):
        document = {"run_id": self.run_id, "database": self.database,
            "app_pid": self.app.pid if hasattr(self, "app") else None,
            "redis_pid": self.processes[0].pid if self.processes else None,
            "app_port": self.app_port, "redis_port": self.redis_port,
            "users": self.args.users, "duration_seconds": self.args.duration,
            "requested_concurrency": self.args.concurrency, "min_free_gb": self.args.min_free_gb,
            "os": platform.platform(), "logical_cpus": os.cpu_count(),
            "java_options": "-Xms256m -Xmx512m", "mysql_environment": self.mysql_environment,
            "jar_sha256": hashlib.sha256(self.jar.read_bytes()).hexdigest(),
            "cases": self.cases, "failure": failure,
            "passed": failure is None and len(self.cases) == len(self.args.concurrency)
                      and all(case["passed"] for case in self.cases)}
        (self.output / "sustained-results.json").write_text(json.dumps(document, ensure_ascii=False, indent=2), encoding="utf-8")
        if self.rows:
            with open(self.output / "sustained-requests.csv", "w", newline="", encoding="utf-8-sig") as stream:
                writer = csv.DictWriter(stream, fieldnames=list(self.rows[0]))
                writer.writeheader()
                writer.writerows(self.rows)
        lines = ["# 持续有效下单压测 " + self.run_id, "",
            "- 独立测试库：`" + self.database + "`。",
            "- 环境：" + document["os"] + "，逻辑CPU " + str(document["logical_cpus"]) + "；Java堆256～512MB。",
            "- MySQL（版本/隔离级别/锁等待超时）：`" + self.mysql_environment + "`。",
            "- JAR SHA256：`" + document["jar_sha256"] + "`；应用和发压器、Redis、MySQL同机。",
            "- %d个测试用户；每档固定一个热点商品，库存充足，每次请求使用不同用户，50/100两档使用不同商品。" % self.args.users,
            "- 登录态预置在隔离Redis，抽查真实HTTP鉴权，且有一个用户通过实际登录接口获取Cookie；登录准备不计入下单耗时。",
            "- 每个工作线程复用HTTP连接，无思考时间、无客户端重试；请求超时10秒。",
            "- 发起新请求的窗口为%d秒；总耗时包含最后在途请求的排空，TPS以该总耗时计算。" % self.args.duration,
            "- 每0.2秒采样资源：空闲内存连续约1秒低于%.1fGB、CPU连续约5秒≥95%%，或至少100响应后系统错误率>1%%，停止发起新请求。" % self.args.min_free_gb,
            "- 前一档通过、P99<1秒且内存有余量，才进入下一档；该门槛用于本轮加压判断。", "",
            "| 并发 | 总耗时s | 请求 | 成功 | RPS | P95 ms | P99 ms | 系统错误 | 最低空闲GB | 应用峰值MB | 验收 |",
            "| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |"]
        for case in self.cases:
            lines.append("| {concurrency} | {seconds} | {requests} | {successes} | {rps} | {p95_ms} | {p99_ms} | "
                         "{system_errors} | {min_available_memory_gb} | {peak_app_rss_mb} | {passed} |".format(**case))
        lines.extend(["", "## 数据核对与资源", ""])
        for case in self.cases:
            lines.extend(["- " + case["name"] + "：业务码 `" + json.dumps(case["business_codes"]) + "`。",
                "  数据库核对：`" + json.dumps(case["database"], ensure_ascii=False) + "`。",
                "  主机CPU峰值：" + str(case["peak_host_cpu_percent"]) + "%；保护触发：`"
                    + json.dumps(case["protection_reasons"], ensure_ascii=False) + "`。",
                "  MySQL全局计数前：`" + json.dumps(case["mysql_before"]) + "`。",
                "  MySQL全局计数后：`" + json.dumps(case["mysql_after"]) + "`。"])
        lines.extend(["", "## 结论范围", "",
            "整轮验收：**" + ("通过" if document["passed"] else "未全部完成或未通过") + "**。",
            "每档检查库存=初始库存-请求数、两张订单表数量、重复购买、孤立订单、关联一致性、成交价/数量/状态，并抽查订单详情。",
            "这是一台电脑上的30秒级闭环有效写入测试；固定热点库存行，未调整连接池、数据库或业务实现。",
            "MySQL状态是服务器全局计数，可能受同机其他业务影响；不能将该结果直接当作最大容量或生产环境性能。",
            "临时应用和Redis退出时关闭；测试库保留供核对。", "",
            "原始结果：[JSON](../../target/loadtest/" + self.run_id + "/sustained-results.json)，"
            "[逐请求CSV](../../target/loadtest/" + self.run_id + "/sustained-requests.csv)。"])
        if failure:
            lines.extend(["", "停止原因：`" + failure + "`。"])
        destination = BACKEND / "loadtest" / "reports" / (self.run_id + "-sustained.md")
        destination.parent.mkdir(exist_ok=True)
        destination.write_text("\n".join(lines) + "\n", encoding="utf-8")
        self.progress("持续压测报告：" + str(destination) + "；整轮通过=" + str(document["passed"]))
        return document["passed"]

    def run(self):
        if psutil is None:
            raise RuntimeError("持续测试需要 psutil，以执行资源保护")
        if not os.environ.get("MYSQL_PWD"):
            raise RuntimeError("请使用 MYSQL_PWD 环境变量提供数据库密码")
        self.jar = BACKEND / "target" / "flashbuy-backend-0.0.1-SNAPSHOT.jar"
        if not self.jar.exists():
            raise RuntimeError("请先构建后端JAR")
        if max(p.stat().st_mtime for p in (BACKEND / "src" / "main").rglob("*") if p.is_file()) > self.jar.stat().st_mtime:
            raise RuntimeError("JAR比源码旧，请重新构建")
        self.mysql_environment = self.mysql("SELECT VERSION(), @@transaction_isolation, @@innodb_lock_wait_timeout;")
        self.initialize_database()
        failure = None
        try:
            self.start_services()
            self.prepare_sessions()
            warmup = self.load("预热", 1, list(range(1, 201)), 10, 200, 200, measured=False)
            if not warmup["passed"]:
                raise RuntimeError("预热未通过")
            for index, concurrency in enumerate(self.args.concurrency, start=2):
                result = self.stage(concurrency, index)
                if not result["eligible_for_next_stage"]:
                    failure = "当前档未满足继续加压门槛，停止后续档位"
                    break
        except Exception as error:
            failure = type(error).__name__ + ": " + str(error)
        finally:
            try:
                passed = self.report(failure)
            finally:
                for process in reversed(self.processes):
                    if process.poll() is None:
                        process.terminate()
                        try:
                            process.wait(timeout=5)
                        except Exception:
                            process.kill()
                            process.wait(timeout=5)
                for stream in self.files:
                    stream.close()
        return passed


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mysql-exe", default="C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe")
    parser.add_argument("--mysql-user", default="root")
    parser.add_argument("--java-exe", default="C:/Program Files/Java/jdk1.8.0_201/bin/java.exe")
    parser.add_argument("--redis-exe", default="D:/Redis/redis-server.exe")
    parser.add_argument("--users", type=int, default=60000)
    parser.add_argument("--duration", type=int, default=30)
    parser.add_argument("--concurrency", default="50,100")
    parser.add_argument("--min-free-gb", type=float, default=1.5)
    args = parser.parse_args()
    args.concurrency = [int(value) for value in args.concurrency.split(",")]
    if not 200 <= args.users <= 100000 or not 5 <= args.duration <= 120 or not args.concurrency or any(c < 1 or c > 200 for c in args.concurrency):
        parser.error("users应在200到100000，duration在5到120，并发在1到200")
    return 0 if SustainedRunner(args).run() else 1


if __name__ == "__main__":
    raise SystemExit(main())
