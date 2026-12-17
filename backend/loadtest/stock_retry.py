"""已知事务结果的confirm/release持久任务退避、应用重启和幂等回放验证。"""
import argparse
import hashlib
import json
import os
import subprocess
import sys
import time
import uuid

from cancel import CancelRunner
from run import BACKEND


class StockRetryRunner(CancelRunner):
    def task_rows(self):
        rows = self.mysql("SELECT action,status,attempts FROM seckill_stock_sync_task ORDER BY action;", database=True)
        return [line.split("\t") for line in rows.splitlines()]

    def wait_tasks(self, done):
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            rows = self.task_rows()
            if len(rows) == 2 and all(int(row[1]) == (1 if done else 0) and int(row[2]) >= 1 for row in rows):
                return rows
            time.sleep(0.3)
        raise RuntimeError("等待库存同步任务状态超时")

    def assert_state(self, confirm_request, release_request):
        values = self.redis_commands(["GET", "flashbuy:seckill:{1}:stock"],
                                     ["GET", "flashbuy:seckill:{2}:stock"],
                                     ["HGET", "flashbuy:seckill:{1}:reservations", "state:" + confirm_request],
                                     ["HGET", "flashbuy:seckill:{2}:reservations", "state:" + release_request])
        self.expect(values, ["0", "1", "CONFIRMED", "RELEASED"], "库存或请求状态不正确")
        self.expect(self.mysql("SELECT COUNT(*) FROM order_info;", database=True), "1", "订单重复或丢失")

    def run(self):
        if not os.environ.get("MYSQL_PWD"):
            raise RuntimeError("请通过MYSQL_PWD提供本机数据库密码")
        self.jar = BACKEND / "target/flashbuy-backend-0.0.1-SNAPSHOT.jar"
        self.initialize_database()
        failure = None
        before, after, replayed = [], [], []
        confirm_request, release_request = uuid.uuid4().hex, uuid.uuid4().hex
        try:
            self.start_services()
            script = (BACKEND / "src/main/resources/lua/seckill-reserve.lua").read_text(encoding="utf-8")
            for goods, request in ((1, confirm_request), (2, release_request)):
                self.seed_goods(goods, 1)
                keys = ["flashbuy:seckill:{%d}:" % goods + suffix
                        for suffix in ("stock", "activity", "reservations")]
                self.expect(self.redis_commands(["EVAL", script, "3"] + keys
                                                + ["1", request, str(int(time.time() * 1000))])[0], 0,
                            "预扣夹具失败")
                self.redis_commands(["HSET", keys[1], "ready", "0"])
            # 确认任务与订单同事务提交；释放任务在另一个事务明确回滚后创建。
            self.mysql("SET time_zone='+08:00'; START TRANSACTION; "
                       "UPDATE miaosha_goods SET stock_count=stock_count-1 WHERE goods_id=1; "
                       "INSERT INTO order_info(request_id,user_id,goods_id,goods_name,goods_count,goods_price,status) "
                       "VALUES('%s',1,1,'重试验证',1,19.90,0); SET @test_order=LAST_INSERT_ID(); "
                       "INSERT INTO miaosha_order(user_id,goods_id,order_id) VALUES(1,1,@test_order); "
                       "INSERT INTO seckill_stock_sync_task(request_id,user_id,goods_id,action,order_id,next_attempt_at) "
                       "VALUES('%s',1,1,'CONFIRM',@test_order,NOW()); COMMIT; "
                       "START TRANSACTION; UPDATE miaosha_goods SET stock_count=stock_count-1 WHERE goods_id=2; "
                       "ROLLBACK; INSERT INTO seckill_stock_sync_task(request_id,user_id,goods_id,action,next_attempt_at) "
                       "VALUES('%s',1,2,'RELEASE',NOW());" % (confirm_request, confirm_request, release_request),
                       database=True)
            before = self.wait_tasks(done=False)
            self.progress("confirm/release遇到缓存未就绪，均已保留待处理任务并设置退避时间")
            self.restart_application()
            self.redis_commands(["HSET", "flashbuy:seckill:{1}:activity", "ready", "1"],
                                ["HSET", "flashbuy:seckill:{2}:activity", "ready", "1"])
            after = self.wait_tasks(done=True)
            self.assert_state(confirm_request, release_request)
            # 模拟Redis已执行但任务完成标记未保存，再次投递相同任务。
            self.mysql("UPDATE seckill_stock_sync_task SET status=0,next_attempt_at=NOW();", database=True)
            replayed = self.wait_tasks(done=True)
            self.assert_state(confirm_request, release_request)
            self.progress("重启后confirm/release任务恢复成功；相同任务再次回放没有重复扣减或加回")
        except Exception as exception:
            failure = str(exception)
            self.progress("库存同步重试验证失败：" + failure)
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
        document = {"database": self.database, "before_restart": before, "after_retry": after,
                    "after_idempotent_replay": replayed, "failure": failure, "passed": failure is None,
                    "jar_sha256": hashlib.sha256(self.jar.read_bytes()).hexdigest()}
        (self.output / "stock-retry-results.json").write_text(json.dumps(document, ensure_ascii=False, indent=2),
                                                           encoding="utf-8")
        report = BACKEND / "loadtest/reports" / (self.run_id + "-stock-retry.md")
        report.write_text("\n".join(["# 下单库存同步任务重启验证 " + self.run_id, "",
                          "- 独立数据库：`" + self.database + "`，使用真实MySQL、Redis和Spring定时任务。",
                          "- 已知提交/回滚结果的任务通过SQL夹具构造；缓存未就绪使首次同步失败，真实停止并重启应用后恢复缓存。",
                          "- 验收：**" + ("通过" if document["passed"] else "失败") + "**。",
                          "- JAR SHA256：`" + document["jar_sha256"] + "`。",
                          "- 任务状态（动作、状态、尝试次数）：`" + json.dumps(document, ensure_ascii=False) + "`。", "",
                          "本验证不测试吞吐，不覆盖预扣结果不明或释放任务落库前进程退出；不代表已经实现超时自动释放。",
                          "临时进程已关闭，测试库保留。原始数据：[JSON](../../target/loadtest/" + self.run_id
                          + "/stock-retry-results.json)。"]) + "\n", encoding="utf-8")
        self.progress("库存任务重试验证报告：" + str(report))
        return document["passed"]


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mysql-exe", default="C:/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe")
    parser.add_argument("--mysql-user", default="root")
    parser.add_argument("--java-exe", default="C:/Program Files/Java/jdk1.8.0_201/bin/java.exe")
    parser.add_argument("--redis-exe", default="D:/Redis/redis-server.exe")
    parser.set_defaults(users=20)
    return 0 if StockRetryRunner(parser.parse_args()).run() else 1


if __name__ == "__main__":
    raise SystemExit(main())
