"""隔离的真实HTTP取消与重启恢复验证，不是吞吐量压测。"""
import argparse
import concurrent.futures
import hashlib
import json
import os
import sys
import time

from run import BACKEND, Runner


class CancelRunner(Runner):
    def expect(self, actual, expected, message):
        if actual != expected:
            raise RuntimeError(message + ": actual=%r, expected=%r" % (actual, expected))

    def place(self, user, goods):
        status, body, _ = self.request("POST", "/miaosha/do_miaosha", self.tokens[user], {"goodsId": goods})
        self.expect((status, body.get("code")), (200, 0), "下单失败")
        return body["data"]["orderId"]

    def cancel(self, user, order):
        status, body, _ = self.request("POST", "/order/cancel/%d" % order, self.tokens[user])
        return status, body.get("code")

    def snapshot(self, goods, order):
        values = list(map(int, self.mysql(
            "SELECT stock_count FROM miaosha_goods WHERE goods_id = %d; "
            "SELECT status FROM order_info WHERE id = %d; "
            "SELECT status FROM order_cancel_stock_task WHERE order_id = %d; "
            "SELECT COUNT(*) FROM miaosha_order WHERE goods_id = %d;" % (goods, order, order, goods),
            database=True).splitlines()))
        values.append(int(self.redis_commands(["GET", "flashbuy:seckill:{%d}:stock" % goods])[0]))
        return dict(zip(("mysql_stock", "order_status", "task_status", "purchases", "redis_stock"), values))

    def check_cancelled_user(self, goods):
        status, body, _ = self.request("POST", "/miaosha/do_miaosha", self.tokens[1], {"goodsId": goods})
        self.expect((status, body.get("code")), (400, 40009), "取消后限购资格丢失")

    def restart_application(self):
        args = list(self.app.args)
        self.app.terminate()
        try:
            self.app.wait(timeout=10)
        except Exception:
            self.app.kill()
            self.app.wait(timeout=5)
            raise
        self.progress("已停止本轮应用进程，保留独立MySQL与临时Redis，开始重启")
        env = os.environ.copy()
        env.update({"MYSQL_URL": "jdbc:mysql://127.0.0.1:3306/" + self.database
                    + "?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai"
                      "&useSSL=false&allowPublicKeyRetrieval=true",
                    "MYSQL_USERNAME": self.args.mysql_user, "MYSQL_PASSWORD": os.environ["MYSQL_PWD"],
                    "REDIS_HOST": "127.0.0.1", "REDIS_PORT": str(self.redis_port),
                    "REDIS_PASSWORD": "", "REDIS_DATABASE": "0"})
        self.app = self.start(args, "application-restarted", env)
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            if self.app.poll() is not None:
                raise RuntimeError("重启的应用提前退出，见隔离日志")
            try:
                if self.request("GET", "/api/health")[0] == 200:
                    return
            except (OSError, ValueError):
                pass
            time.sleep(0.2)
        raise RuntimeError("等待应用重启超时")

    def run(self):
        if not os.environ.get("MYSQL_PWD"):
            raise RuntimeError("请通过MYSQL_PWD提供本机数据库密码")
        self.jar = BACKEND / "target/flashbuy-backend-0.0.1-SNAPSHOT.jar"
        if not self.jar.exists():
            raise RuntimeError("请先构建后端JAR")
        self.initialize_database()
        checks = []
        failure = None
        try:
            self.start_services()
            self.tokens = dict(self.login(user) for user in (1, 2))
            self.seed_goods(1, 1)
            order = self.place(1, 1)
            with concurrent.futures.ThreadPoolExecutor(max_workers=20) as pool:
                results = list(pool.map(lambda _: self.cancel(1, order), range(20)))
            self.expect(results, [(200, 0)] * 20, "并发取消响应错误")
            snapshot = self.snapshot(1, order)
            self.expect(snapshot, {"mysql_stock": 1, "order_status": 2, "task_status": 1,
                                   "purchases": 1, "redis_stock": 1}, "并发取消数据不一致")
            self.check_cancelled_user(1)
            self.place(2, 1)
            self.expect(self.snapshot(1, order)["redis_stock"], 0, "其他用户未使用恢复后的库存")
            checks.append({"name": "20并发取消只恢复一次，保留限购，其他用户可购买", "passed": True,
                           "cancel_requests": len(results), "after_cancel": snapshot})
            self.progress("真实HTTP并发取消验证通过：20次取消只恢复1件，限购保留，其他用户可购买")

            for user in range(3, 12):
                _, token = self.login(user)
                self.tokens[user] = token
            self.seed_goods(3, 5)
            mixed_order = self.place(1, 3)

            def mixed_request(index):
                if index % 2 == 0:
                    return self.cancel(1, mixed_order)
                status, body, _ = self.request("POST", "/miaosha/do_miaosha",
                                                self.tokens[index // 2 + 2], {"goodsId": 3})
                return status, body.get("code")

            with concurrent.futures.ThreadPoolExecutor(max_workers=20) as pool:
                mixed_results = list(pool.map(mixed_request, range(20)))
            self.expect(all(result in ((200, 0), (400, 40008)) for result in mixed_results), True,
                        "混合下单取消出现异常响应")
            active = int(self.mysql("SELECT COUNT(*) FROM order_info WHERE goods_id = 3 AND status = 0;",
                                    database=True))
            mixed_snapshot = self.snapshot(3, mixed_order)
            self.expect(mixed_snapshot["mysql_stock"], 5 - active, "混合请求MySQL库存与有效订单不一致")
            self.expect(mixed_snapshot["redis_stock"], 5 - active, "混合请求Redis库存不一致")
            self.expect((mixed_snapshot["order_status"], mixed_snapshot["task_status"]), (2, 1),
                        "混合请求取消或任务未完成")
            self.check_cancelled_user(3)
            checks.append({"name": "20并发混合下单与取消，两边库存与有效订单数一致", "passed": True,
                           "active_orders": active, "snapshot": mixed_snapshot})
            self.progress("真实HTTP混合验证通过：并发下单和取消，库存与有效订单一致")

            self.seed_goods(2, 1)
            order = self.place(1, 2)
            # 使用缓存未就绪模拟本次同步失败，保留登录会话，不影响其他商品。
            self.redis_commands(["HSET", "flashbuy:seckill:{2}:activity", "ready", "0"])
            self.expect(self.cancel(1, order), (200, 0), "同步失败影响了数据库取消结果")
            before = self.snapshot(2, order)
            self.expect(before, {"mysql_stock": 1, "order_status": 2, "task_status": 0,
                                 "purchases": 1, "redis_stock": 0}, "持久取消任务未保留")
            self.restart_application()
            self.redis_commands(["HSET", "flashbuy:seckill:{2}:activity", "ready", "1"])
            deadline = time.monotonic() + 30
            after = self.snapshot(2, order)
            while after["task_status"] != 1 and time.monotonic() < deadline:
                time.sleep(0.3)
                after = self.snapshot(2, order)
            self.expect(after, {"mysql_stock": 1, "order_status": 2, "task_status": 1,
                                "purchases": 1, "redis_stock": 1}, "应用重启后任务未恢复")
            self.expect(self.cancel(1, order), (200, 0), "重启后重复取消失败")
            self.expect(self.snapshot(2, order)["redis_stock"], 1, "重启后重复取消多加库存")
            self.check_cancelled_user(2)
            self.place(2, 2)
            self.expect(self.snapshot(2, order)["redis_stock"], 0, "重试恢复的库存不能正常使用")
            checks.append({"name": "缓存未就绪取消成功，应用重启后定时任务恢复库存", "passed": True,
                           "before_restart": before, "after_retry": after})
            self.progress("真实应用重启验证通过：数据库任务保留，定时重试恢复库存且不重复加回")
        except Exception as exception:
            failure = str(exception)
            self.progress("取消验证未通过：" + failure)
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
        document = {"database": self.database, "app_port": self.app_port, "redis_port": self.redis_port,
                    "jar_sha256": hashlib.sha256(self.jar.read_bytes()).hexdigest(), "checks": checks,
                    "failure": failure, "passed": failure is None and len(checks) == 3}
        (self.output / "cancel-results.json").write_text(json.dumps(document, ensure_ascii=False, indent=2),
                                                       encoding="utf-8")
        report = BACKEND / "loadtest/reports" / (self.run_id + "-cancel.md")
        lines = ["# 取消库存与应用重启验证 " + self.run_id, "",
                 "- 独立测试库：`" + self.database + "`。",
                 "- 使用真实HTTP、Redis和MySQL；第一次失败使用ready=0模拟缓存未就绪，并真实停止、重启应用。",
                 "- JAR SHA256：`" + document["jar_sha256"] + "`。",
                 "- 验收：**" + ("通过" if document["passed"] else "失败") + "**。", ""]
        for check in checks:
            lines.append("- " + check["name"] + "：`" + json.dumps(check, ensure_ascii=False) + "`。")
        lines.extend(["", "这是正确性与取消任务恢复验证，不测TPS；未模拟Redis进程宕机、网络丢包、数据库提交结果不明或Redis数据丢失。",
                      "此恢复仅覆盖取消任务，不表示下单confirm/release已具备持久重试。",
                      "临时应用、Redis已关闭；测试库保留。原业务库未参与测试。",
                      "原始结果：[cancel-results.json](../../target/loadtest/" + self.run_id + "/cancel-results.json)。"])
        if failure:
            lines.extend(["", "失败原因：`" + failure + "`。"])
        report.write_text("\n".join(lines) + "\n", encoding="utf-8")
        self.progress("取消与重启验证报告：" + str(report))
        return document["passed"]


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mysql-exe", default="C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe")
    parser.add_argument("--mysql-user", default="root")
    parser.add_argument("--java-exe", default="C:/Program Files/Java/jdk1.8.0_201/bin/java.exe")
    parser.add_argument("--redis-exe", default="D:/Redis/redis-server.exe")
    parser.set_defaults(users=20)
    return 0 if CancelRunner(parser.parse_args()).run() else 1


if __name__ == "__main__":
    raise SystemExit(main())
