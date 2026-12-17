"""少库存/重复提交的大批次A/B压测：历史MySQL版与当前Redis预扣版，独立数据和资源保护。"""
import argparse
from collections import defaultdict
import copy
import csv
from datetime import datetime, timedelta, timezone
import gc
import hashlib
import json
import os
from pathlib import Path
import statistics
import subprocess
import sys
import threading
import time

from run import BACKEND, percentile, psutil
from sustained import SustainedRunner


class ContentionRunner(SustainedRunner):
    def schema_metrics(self):
        # 查询不选择默认数据库，避免观察SQL本身被算进受测schema。
        sql = """SELECT
COALESCE(SUM(CASE WHEN DIGEST_TEXT LIKE 'SELECT %%' THEN COUNT_STAR ELSE 0 END),0),
COALESCE(SUM(CASE WHEN DIGEST_TEXT LIKE 'UPDATE %%' THEN COUNT_STAR ELSE 0 END),0),
COALESCE(SUM(CASE WHEN DIGEST_TEXT LIKE 'INSERT %%' THEN COUNT_STAR ELSE 0 END),0),
COALESCE(SUM(SUM_ROWS_EXAMINED),0)
FROM performance_schema.events_statements_summary_by_digest WHERE SCHEMA_NAME = '%s';""" % self.database
        values = list(map(int, self.mysql(sql).split("\t")))
        return dict(zip(("selects", "updates", "inserts", "rows_examined"), values))

    def seed_goods(self, goods_id, stock):
        super().seed_goods(goods_id, stock)
        self.stage_schema_before = self.schema_metrics()
        self.stage_mysql_before = self.mysql_counters()

    def database_check(self, goods_id, initial_stock, expected_orders):
        # 在验收查询前取快照，只观察HTTP发流窗口内的SQL。
        self.stage_schema_after = self.schema_metrics()
        self.stage_mysql_after = self.mysql_counters()
        result = super().database_check(goods_id, initial_stock, expected_orders)
        if self.args.mode == "mysql":
            # 两版均有登录Redis；历史版本不使用库存Key，不能要求其Redis库存随MySQL改变。
            for name in ("redis_stock", "pending_reservations", "confirmed_reservations"):
                result.pop(name)
            result["passed"] = (result["remaining_stock"] == initial_stock - expected_orders
                                and result["orders"] == expected_orders and result["purchases"] == expected_orders
                                and result["duplicate_user_groups"] == result["orphan_orders"]
                                == result["mismatched_links"] == result["invalid_snapshots"] == 0)
        return result

    def stage(self, kind, concurrency, goods_id):
        available = psutil.virtual_memory().available / 1024 ** 3
        if available < self.args.min_free_gb:
            raise RuntimeError("本档前可用内存低于保护线")
        name = "%s-%s-C%d-R%d" % (self.args.mode, kind, concurrency, self.args.repeat)
        users = list(range(1, self.args.requests + 1)) if kind == "scarce" else [1] * self.args.requests
        expected = 5 if kind == "scarce" else 1
        stop, abort = threading.Event(), threading.Event()
        samples, reasons = [], []
        self.current_load_completed = self.current_load_system_errors = 0
        monitor = threading.Thread(target=self.monitor, args=(name, stop, abort, samples, reasons), daemon=True)
        app = psutil.Process(self.app.pid)
        driver = psutil.Process()
        app_cpu = sum(app.cpu_times()[:2])
        driver_cpu = sum(driver.cpu_times()[:2])
        first_row = len(self.rows)
        monitor.start()
        try:
            result = self.load(name, goods_id, users, concurrency, 5, expected, abort_event=abort)
        finally:
            stop.set()
            monitor.join(timeout=3)
        rows = self.rows[first_row:]
        rejections = [row["latency_ms"] for row in rows
                      if row["http_status"] == 400 and row["business_code"] in (40008, 40009)]
        result.update({"mode": self.args.mode, "kind": kind, "repeat": self.args.repeat,
                       "target_requests": self.args.requests, "aborted": abort.is_set(),
                       "rejections": len(rejections),
                       "rejection_p95_ms": percentile(rejections, 95) if rejections else None,
                       "rejection_p99_ms": percentile(rejections, 99) if rejections else None,
                       "schema_sql_delta": {key: self.stage_schema_after[key] - value
                                            for key, value in self.stage_schema_before.items()},
                       "schema_sql_observed": self.stage_schema_after["selects"] > self.stage_schema_before["selects"],
                       "mysql_before": self.stage_mysql_before, "mysql_after": self.stage_mysql_after,
                       "min_free_gb": min(row["available_memory_gb"] for row in samples) if samples else available,
                       "peak_app_rss_mb": max(row["app_rss_mb"] for row in samples) if samples else None,
                       "peak_driver_rss_mb": max(row["driver_rss_mb"] for row in samples) if samples else None,
                       "host_cpu_mean": statistics.mean(row["host_cpu_percent"] for row in samples) if samples else None,
                       "host_cpu_peak": max(row["host_cpu_percent"] for row in samples) if samples else None,
                       "app_cpu_seconds": round(sum(app.cpu_times()[:2]) - app_cpu, 3),
                       "driver_cpu_seconds": round(sum(driver.cpu_times()[:2]) - driver_cpu, 3),
                       "protection_reasons": reasons, "resource_samples": samples})
        result["passed"] = (result["passed"] and not abort.is_set()
                            and result["requests"] == self.args.requests)
        expected_codes = {"0": expected, "40008" if kind == "scarce" else "40009": self.args.requests - expected}
        result["passed"] = result["passed"] and result["business_codes"] == expected_codes
        self.progress("%s：拒绝P99 %.2fms，schema SQL=%s，最低内存%.2fGB" % (
            name, result["rejection_p99_ms"] or 0, result["schema_sql_delta"], result["min_free_gb"]))
        return result

    def run(self):
        self.jar = Path(self.args.jar).resolve()
        if not self.jar.exists():
            raise RuntimeError("受测JAR不存在")
        if psutil.virtual_memory().available < 2 * 1024 ** 3:
            raise RuntimeError("应用启动前可用内存不足2GB")
        self.mysql_environment = self.mysql("SELECT VERSION(), @@transaction_isolation, @@innodb_lock_wait_timeout;")
        self.initialize_database()
        failure = None
        try:
            self.start_services()
            self.prepare_sessions()
            warmups = [("warm-valid", list(range(1, 501)), 20, 500, 500),
                       ("warm-scarce", list(range(1, 1001)), 50, 5, 5),
                       ("warm-duplicate", [1] * 1000, 50, 5, 1)]
            for goods, (name, users, concurrency, stock, expected) in enumerate(warmups, 1):
                result = self.load(name, goods, users, concurrency, stock, expected, measured=False)
                if not result["passed"]:
                    raise RuntimeError("预热验收失败，停止本版本")
            goods_id = 100
            for concurrency in self.args.concurrency:
                for kind in ("scarce", "duplicate"):
                    result = self.stage(kind, concurrency, goods_id)
                    goods_id += 1
                    if not result["passed"] or result["p99_ms"] >= 1000:
                        raise RuntimeError("本档未通过或P99达到1秒，停止继续加压")
        except Exception as exception:
            failure = type(exception).__name__ + ": " + str(exception)
            self.progress("本版本停止：" + failure)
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
        document = {"run_id": self.run_id, "mode": self.args.mode, "repeat": self.args.repeat,
                    "database": self.database, "app_pid": self.app.pid if hasattr(self, "app") else None,
                    "redis_pid": self.processes[0].pid if self.processes else None,
                    "app_port": self.app_port, "redis_port": self.redis_port,
                    "jar_sha256": hashlib.sha256(self.jar.read_bytes()).hexdigest(),
                    "mysql_environment": self.mysql_environment, "cases": self.cases,
                    "failure": failure, "passed": failure is None
                    and len(self.cases) == 2 * len(self.args.concurrency)
                    and all(case["passed"] for case in self.cases)}
        (self.output / "contention-results.json").write_text(json.dumps(document, ensure_ascii=False, indent=2),
                                                           encoding="utf-8")
        if self.rows:
            with (self.output / "contention-requests.csv").open("w", encoding="utf-8-sig", newline="") as stream:
                writer = csv.DictWriter(stream, fieldnames=list(self.rows[0]))
                writer.writeheader()
                writer.writerows(self.rows)
        self.progress("本版本完成：%s R%d，验收=%s，结果=%s" % (
            self.args.mode, self.args.repeat, document["passed"], self.output))
        return document


def save_comparison(group_id, args, runs):
    groups = defaultdict(list)
    for run in runs:
        for case in run["cases"]:
            groups[(case["kind"], case["concurrency"], run["mode"])].append(case)
    comparisons = []
    lines = ["# 大批次少库存与重复提交对照 " + group_id, "",
             "- 基线：历史提交9086dd9重新构建的纯MySQL下单版；两版均使用Redis Cookie鉴权。",
             "- 当前：工作区Redis预扣、MySQL同步下单、Redis确认版；未接入MQ或限流。",
             "- 每场景每轮%d请求、库存5；并发%s；共%d轮，版本顺序逐轮反向，第一轮为MySQL→Redis。" % (
                 args.requests, "/".join(map(str, args.concurrency)), args.rounds),
             "- 每版每轮单独新建数据库和临时Redis，逐个启动应用；JVM堆256～512MB，连接池使用各版默认配置。",
             "- 先做500次有效下单、1000次少库存请求和1000次重复请求预热，均不计入正式测量。",
             "- 登录态在独立Redis预置，抽查真实HTTP鉴权，一个账号走实际登录；用户准备不计入测量。",
             "- 保护线：可用内存连续约1秒低于1.5GB、CPU连续约5秒≥95%、100响应后系统错误率>1%；单档P99≥1秒停止继续加压。",
             "- 每线程复用HTTP连接，无客户端重试；请求超时10秒，有限请求闭环发压。", "",
             "| 场景 | 并发 | MySQL请求QPS | Redis请求QPS | QPS变化 | MySQL拒绝P99 ms | Redis拒绝P99 ms | MySQL SELECT数 | Redis SELECT数 |",
             "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"]
    for kind in ("scarce", "duplicate"):
        for concurrency in args.concurrency:
            sides = {}
            for mode in ("mysql", "redis"):
                cases = groups[(kind, concurrency, mode)]
                valid = len(cases) == args.rounds and all(case["passed"] for case in cases)
                if valid:
                    sides[mode] = {"qps": statistics.median(case["rps"] for case in cases),
                                   "rejection_p99_ms": statistics.median(case["rejection_p99_ms"] for case in cases),
                                   "selects": statistics.median(case["schema_sql_delta"]["selects"] for case in cases)
                                   if all(case["schema_sql_observed"] for case in cases) else None}
            if len(sides) != 2:
                lines.append("| %s | %d | 未完成同条件验收 | — | — | — | — | — | — |" % (kind, concurrency))
                continue
            old, new = sides["mysql"], sides["redis"]
            change = (new["qps"] / old["qps"] - 1) * 100
            comparisons.append({"kind": kind, "concurrency": concurrency,
                                "mysql": old, "redis": new, "qps_change_percent": change})
            lines.append("| %s | %d | %.2f | %.2f | %+.2f%% | %.2f | %.2f | %s | %s |" % (
                "多人抢5件" if kind == "scarce" else "同用户重复提交", concurrency,
                old["qps"], new["qps"], change, old["rejection_p99_ms"], new["rejection_p99_ms"],
                old["selects"] if old["selects"] is not None else "未观测",
                new["selects"] if new["selects"] is not None else "未观测"))
    lines.extend(["", "表中QPS、拒绝P99、SELECT数为各自多轮值的中位数；拒绝P99不是全体响应P99。",
                  "每场景只有5单或1单成功，QPS主要反映快速拒绝能力，不能作为成功订单写入TPS或最大容量。",
                  "SELECT数来自performance_schema按独立schema的语句摘要，在准备完成后、验收查询前取差值；包含该schema内后台查询。",
                  "MySQL全局行锁计数受同机其他业务影响，只作为辅助证据；发压器、应用和数据库同机，也可能由客户端或本机资源限制。",
                  "历史基线是重新构建的9086dd9，不是12月14日报告使用的原始JAR；对比的是两个版本整体实现，不是Redis单因素实验。", "",
                  "## 每轮原始数据", ""])
    for run in runs:
        lines.extend(["- %s R%d：验收=%s，数据库`%s`，JAR SHA256=`%s`。" % (
            run["mode"], run["repeat"], run["passed"], run["database"], run["jar_sha256"]),
            "  [JSON](../../target/loadtest/%s/contention-results.json)，[CSV](../../target/loadtest/%s/contention-requests.csv)。" % (
                run["run_id"], run["run_id"])])
        if run["failure"]:
            lines.append("  停止原因：`" + run["failure"] + "`。")
    cases = [case for run in runs for case in run["cases"]]
    aggregate = {"requests": sum(case["requests"] for case in cases),
                 "successes": sum(case["successes"] for case in cases),
                 "system_errors": sum(case["system_errors"] for case in cases),
                 "min_free_gb": min((case["min_free_gb"] for case in cases), default=None),
                 "peak_app_rss_mb": max((case["peak_app_rss_mb"] or 0 for case in cases), default=None),
                 "protection_triggers": sum(bool(case["protection_reasons"]) for case in cases)}
    lines.extend(["", "## 正确性与资源", "",
                  "- 正式请求%d次，成功下单%d次，系统错误%d次；资源保护触发%d次。" % (
                      aggregate["requests"], aggregate["successes"], aggregate["system_errors"], aggregate["protection_triggers"]),
                  "- 最低可用内存%sGB，应用峰值RSS %sMB。" % (aggregate["min_free_gb"], aggregate["peak_app_rss_mb"]), "",
                  "每个多人场景要求恰好成功5单、其余售罄；重复场景要求恰好1单、其余为重复购买拒绝。",
                  "两版均核对数据库库存、订单数、唯一性、关联与快照；Redis版额外核对库存一致、无PENDING、确认数等于订单数。",
                  "取消、故障注入、Redis数据丢失、MQ与限流不属于本轮负载；临时进程退出后关闭，测试库保留。"])
    report = BACKEND / "loadtest/reports" / (group_id + "-contention.md")
    report.write_text("\n".join(lines) + "\n", encoding="utf-8")
    summary = {"group_id": group_id, "requests_per_case": args.requests,
               "comparisons": comparisons, "aggregate": aggregate, "runs": runs,
               "passed": len(runs) == 2 * args.rounds and all(run["passed"] for run in runs)}
    destination = BACKEND / "target/loadtest" / (group_id + "-contention-summary.json")
    destination.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print("对照报告：" + str(report), flush=True)
    return summary


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mysql-exe", default="C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe")
    parser.add_argument("--mysql-user", default="root")
    parser.add_argument("--java-exe", default="C:/Program Files/Java/jdk1.8.0_201/bin/java.exe")
    parser.add_argument("--redis-exe", default="D:/Redis/redis-server.exe")
    parser.add_argument("--baseline-jar", type=Path, required=True)
    parser.add_argument("--current-jar", type=Path, default=BACKEND / "target/flashbuy-backend-0.0.1-SNAPSHOT.jar")
    parser.add_argument("--concurrency", default="50,100,200")
    parser.add_argument("--requests", type=int, default=10000)
    parser.add_argument("--rounds", type=int, default=2)
    parser.add_argument("--min-free-gb", type=float, default=1.5)
    args = parser.parse_args()
    args.concurrency = [int(value) for value in args.concurrency.split(",")]
    args.users = args.requests
    if (psutil is None or not os.environ.get("MYSQL_PWD") or not 1000 <= args.requests <= 50000
            or not 1 <= args.rounds <= 3 or not args.concurrency
            or any(value < 20 or value > 300 for value in args.concurrency)):
        parser.error("需要psutil、MYSQL_PWD；requests为1000～50000，rounds为1～3，并发为20～300")
    for jar in (args.baseline_jar, args.current_jar):
        if not jar.exists():
            parser.error("JAR不存在：" + str(jar))
    group_id = datetime.now(timezone(timedelta(hours=8))).strftime("%Y%m%d_%H%M%S")
    runs = []
    try:
        for repeat in range(1, args.rounds + 1):
            modes = ("mysql", "redis") if repeat % 2 else ("redis", "mysql")
            for mode in modes:
                options = copy.copy(args)
                options.mode, options.repeat = mode, repeat
                options.jar = args.baseline_jar if mode == "mysql" else args.current_jar
                runner = ContentionRunner(options)
                print("开始%s R%d，可用内存%.2fGB" % (
                    mode, repeat, psutil.virtual_memory().available / 1024 ** 3), flush=True)
                runs.append(runner.run())
                del runner
                gc.collect()
                if psutil.virtual_memory().available < 2 * 1024 ** 3:
                    raise RuntimeError("本版本退出后可用内存不足2GB，停止启动下一版本")
    finally:
        document = save_comparison(group_id, args, runs)
    return 0 if document["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
