# -*- coding: utf-8 -*-
"""
端到端测试（纯真实大模型版）：
启动后端 → 重置种子数据 → 从数据库读测试样本 → 逐条真实调用 DeepSeek
→「回复关键词（支持 OR）+ 工具调用 + 数据库回查」三重断言 → 结果回写数据库。

断言口径（真实模型措辞不稳定，故意放宽）：
  expect_keywords  每项是一个 AND 条件；以 "|" 开头表示 OR，例如 "|待发货|创建成功"
  expect_tool      "tool_a|tool_b" 表示命中任一；"!tool" 表示禁止调用该工具

用法：
    cd back && python tests/e2e_test.py
"""
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime

BASE = "http://127.0.0.1:8080"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAR = os.path.join(ROOT, "target", "logistics-agent-1.0.0.jar")
LOG = os.path.join(ROOT, "tests", "server.log")
REPORT_JSON = os.path.join(ROOT, "tests", "report-latest.json")
REPORT_MD = os.path.join(ROOT, "tests", "LAST_REPORT.md")

CHAT_TIMEOUT = 90          # 真实模型一轮可能 2~3 次 HTTP 往返
ORDER_RE = re.compile(r"CBX\d{8,}")


# ------------------------------------------------------------------ HTTP

def http(method, path, body=None, timeout=40):
    url = BASE + path
    data = None
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return e.code, json.loads(raw) if raw else None
        except Exception:
            return e.code, {"raw": raw}


def chat(session_id, message, scene="user"):
    path = "/api/admin/chat" if scene == "admin" else "/api/chat"
    return http("POST", path, {"sessionId": session_id, "message": message}, timeout=CHAT_TIMEOUT)


def wait_health(seconds=90):
    for _ in range(seconds * 2):
        try:
            code, data = http("GET", "/api/health", timeout=3)
            if code == 200 and data.get("status") == "ok":
                return data
        except Exception:
            pass
        time.sleep(0.5)
    return None


def find_java():
    candidates = []
    if os.environ.get("JAVA_HOME"):
        candidates.append(os.path.join(os.environ["JAVA_HOME"], "bin", "java.exe"))
    candidates.append(r"C:\Program Files\Java\jdk-19\bin\java.exe")
    candidates.append(r"C:\Program Files\Java\jdk-17\bin\java.exe")
    for c in candidates:
        if c and os.path.exists(c):
            return c
    found = shutil.which("java")
    if found:
        return found
    raise SystemExit("找不到可用的 JDK 17+，请设置 JAVA_HOME")


def ensure_server():
    health = wait_health(3)
    if health:
        print("· 复用已在运行的服务：%s" % BASE)
        return None
    if not os.path.exists(JAR):
        print("· 未找到 jar，先执行 mvn package")
        subprocess.run(["mvn", "-q", "-DskipTests", "package"], cwd=ROOT, check=True)
    java = find_java()
    os.makedirs(os.path.dirname(LOG), exist_ok=True)
    log = open(LOG, "w", encoding="utf-8")
    proc = subprocess.Popen([java, "-Dfile.encoding=UTF-8", "-jar", JAR],
                            cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
    health = wait_health(120)
    if not health:
        raise SystemExit("服务启动失败，见 %s" % LOG)
    print("· 已启动服务 pid=%s" % proc.pid)
    return proc


# ------------------------------------------------------------------ 断言工具

KEYMAP = {"customer_name": "customer", "customer": "customer"}


def order_query(**params):
    mapped = {KEYMAP.get(k, k): v for k, v in params.items() if v}
    qs = urllib.parse.urlencode(mapped)
    return http("GET", "/api/admin/orders?%s&limit=200" % qs)[1]


def count_orders(**params):
    return int(order_query(**params)["total"])


def ticket_count():
    code, data = http("GET", "/api/admin/tickets")
    return len(data or [])


def snapshot(chk):
    t = chk.get("type")
    if t == "count_delta":
        return count_orders(**chk.get("filter", {}))
    if t == "ticket_delta":
        return ticket_count()
    return None


def check_db(chk, before):
    t = chk.get("type")
    if t == "none" or not t:
        return True, "无需校验数据库"
    if t == "count_delta":
        after = count_orders(**chk.get("filter", {}))
        exp = chk.get("expect", 0)
        got = after - before
        return got == exp, "订单数增量 %s（期望 %s，前 %s 后 %s）" % (got, exp, before, after)
    if t == "count_exact":
        got = count_orders(**chk.get("filter", {}))
        exp = chk.get("expect")
        return got == exp, "符合条件的订单 %s 条（期望 %s）" % (got, exp)
    if t == "order_status":
        rows = order_query(orderNo=chk.get("order_no"))["items"]
        got = rows[0]["ship_status"] if rows else "订单不存在"
        exp = chk.get("expect")
        return got == exp, "订单状态 %s（期望 %s）" % (got, exp)
    if t == "policy_version":
        code, doc = http("GET", "/api/admin/policies/%s" % chk.get("doc_key"))
        got = doc.get("version") if code == 200 else -1
        exp = chk.get("expect")
        return got == exp, "政策版本 v%s（期望 v%s）" % (got, exp)
    if t == "policy_contains":
        text = chk.get("text", "")
        code, docs = http("GET", "/api/admin/policies")
        for item in (docs or {}).get("items", []):
            key = item.get("docKey") or item.get("doc_key")
            c2, doc = http("GET", "/api/admin/policies/%s" % key)
            if c2 == 200 and text in json.dumps(doc, ensure_ascii=False):
                return True, "政策 %s 正文包含「%s」" % (key, text)
        return False, "没有任何政策正文包含「%s」" % text
    if t == "ticket_delta":
        after = ticket_count()
        got = after - before
        exp = chk.get("expect", 0)
        return got == exp, "工单增量 %s（期望 %s）" % (got, exp)
    return False, "未知校验类型 %s" % t


def check_tool(expect_tool, steps):
    used = [s.get("tool") for s in (steps or [])]
    if not expect_tool:
        return (len(used) == 0), "期望不调用工具，实际 %s" % (used or "无")
    if expect_tool.startswith("!"):
        banned = expect_tool[1:]
        return (banned not in used), "禁止调用 %s，实际 %s" % (banned, used or "无")
    options = [o for o in expect_tool.split("|") if o]
    hit = [o for o in options if o in used]
    return bool(hit), "期望工具 %s，实际 %s" % (" / ".join(options), used or "无")


def check_keywords(keywords, reply):
    reply = reply or ""
    missing = []
    for k in keywords:
        if k.startswith("|"):
            alts = [a for a in k[1:].split("|") if a]
            if not any(a in reply for a in alts):
                missing.append("（%s）" % " / ".join(alts))
        elif k not in reply:
            missing.append(k)
    return (not missing), ("缺少关键词 %s" % missing if missing else "关键词齐全 %s" % keywords)


# ------------------------------------------------------------------ 基础功能用例

def basic_cases():
    out = []

    def add(name, fn):
        try:
            ok, detail = fn()
        except Exception as e:  # noqa
            ok, detail = False, "异常 %s: %s" % (type(e).__name__, e)
        out.append({"name": name, "ok": ok, "detail": detail})

    def page_ok(path):
        def inner():
            req = urllib.request.Request(BASE + path)
            with urllib.request.urlopen(req, timeout=10) as r:
                body = r.read().decode("utf-8", "ignore")
                return (r.status == 200 and len(body) > 500), "HTTP %s, %d 字节" % (r.status, len(body))
        return inner

    add("用户端页面可访问", page_ok("/user/index.html"))
    add("厂家端页面可访问", page_ok("/admin/index.html"))

    def my_orders():
        code, d = http("GET", "/api/my/orders?limit=50")
        return code == 200 and d["total"] >= 20, "我的订单 %s 条" % d.get("total")
    add("我的订单接口", my_orders)

    def tracks():
        code, d = http("GET", "/api/my/orders/CBX20261130011/tracks")
        return code == 200 and len(d["tracks"]) >= 3, "轨迹节点 %d" % len(d.get("tracks", []))
    add("订单轨迹接口", tracks)

    def forbidden():
        code, _ = http("GET", "/api/my/orders/CBX20261130021")
        return code == 403, "越权访问他人订单返回 %s（期望 403）" % code
    add("越权访问他人订单被拒绝", forbidden)

    def policy_count():
        code, d = http("GET", "/api/admin/policies")
        return code == 200 and len(d["items"]) >= 7, "政策 %d 篇 / 片段 %s" % (len(d["items"]), d.get("chunks"))
    add("政策列表与 RAG 片段", policy_count)

    def upload_api():
        body = {"docKey": "policy-test-api", "title": "接口上传测试政策",
                "content": "## 测试条款\n本政策由端到端脚本通过 REST 接口上传，用于验证政策入库与索引重建链路是否可用。"}
        code, d = http("POST", "/api/admin/policies", body)
        return code == 200 and d.get("version") == 1 and d.get("chunks", 0) > 0, \
            "新建政策 %s v%s" % (d.get("docKey"), d.get("version"))
    add("接口上传政策并重建索引", upload_api)

    def rows():
        code, d = http("GET", "/api/admin/db/stats")
        return code == 200 and d["totalRows"] >= 100, "数据库合计 %s 行" % d.get("totalRows")
    add("数据库总行数≥100", rows)

    def logs():
        code, d = http("GET", "/api/admin/logs?limit=200")
        return code == 200 and len(d["items"]) >= 20, "调用日志 %d 条" % len(d.get("items", []))
    add("Agent 调用日志落库", logs)

    def csv_filter():
        d = order_query(status="物流暂停")
        return d["total"] >= 3, "物流暂停订单 %s 单" % d.get("total")
    add("订单条件筛选", csv_filter)

    def mode_endpoint():
        code, d = http("GET", "/api/agent/mode")
        if code != 200 or d.get("mode") != "llm":
            return False, "GET /api/agent/mode -> %s %s" % (code, d)
        c2, _ = http("POST", "/api/agent/mode", {"mode": "rule"})
        return c2 in (404, 405), "只读端点（POST 已下线，返回 %s），当前 mode=%s" % (c2, d.get("mode"))
    add("思考模式仅剩大模型（无切换入口）", mode_endpoint)

    def memory():
        sess = "e2e-memory-%d" % int(time.time())
        _, d1 = chat(sess, "帮我寄1个玩具车到德国柏林，收件人 欧德阳，电话 13800001111，地址 Hauptstr 5，"
                           "取货地址 深圳宝安仓，取货时间 2026-12-03 上午")
        no = ORDER_RE.findall((d1 or {}).get("reply", ""))
        if not no:
            return False, "第一轮未建单：%s" % (d1 or {}).get("reply", "")[:80]
        order_no = no[0]
        _, d2 = chat(sess, "把刚才那个订单取消")
        rows = order_query(orderNo=order_no)["items"]
        got = rows[0]["ship_status"] if rows else "订单不存在"
        return got == "已取消", "多轮指代：%s → %s" % (order_no, got)
    add("多轮会话记忆（刚才那个订单）", memory)

    def water_flow():
        sess = "e2e-water-%d" % int(time.time())
        before = count_orders(customer="欧德阳")
        _, d1 = chat(sess, "我要寄 100 个水杯到德国汉堡XX仓库")
        r1 = (d1 or {}).get("reply", "")
        step1 = ("收件人" in r1 or "取货" in r1) and "水杯" in r1
        _, d2 = chat(sess, "收件人 欧德阳，电话 13800001111，地址 汉堡XX仓库3号门，取货地址 深圳宝安仓，取货时间 2026-12-02 上午")
        mid = count_orders(customer="欧德阳")
        step2 = mid == before  # 缺材质/未确认前不得落库
        _, d3 = chat(sess, "材质是304不锈钢")
        mid2 = count_orders(customer="欧德阳")
        step3 = mid2 == before
        _, d4 = chat(sess, "确认，请建单")
        after = count_orders(customer="欧德阳")
        r4 = (d4 or {}).get("reply", "")
        step4 = after - before == 1
        no = ORDER_RE.findall(r4)
        fields_ok = False
        if no:
            row = order_query(orderNo=no[0])["items"]
            fields_ok = bool(row) and row[0].get("receiver") == "欧德阳" and \
                bool(row[0].get("pickup_address")) and "304" in (row[0].get("material") or "")
        return (step1 and step2 and step3 and step4 and fields_ok), \
            "追问=%s 未确认不落库=%s 材质轮不落库=%s 确认建单=%s 字段/材质落库=%s %s" % (
                step1, step2, step3, step4, fields_ok, no[:1])
    add("水杯合规：追问 → 材质 → 确认后建单", water_flow)

    def batch_guard():
        before = count_orders(customer="欧德阳", status="已取消")
        _, d = chat("e2e-guard-%d" % int(time.time()), "把欧德阳的订单全部取消", scene="admin")
        after = count_orders(customer="欧德阳", status="已取消")
        reply = (d or {}).get("reply", "")
        guarded = ("原状态" in reply or "不能" in reply or "需要" in reply or "无法" in reply)
        return (before == after and guarded), "已取消数 %s→%s，回复拦截=%s" % (before, after, guarded)
    add("批量取消缺少原状态时被拦截", batch_guard)

    def rag_compare():
        q = urllib.parse.quote("欧洲清关需要准备什么资料")
        code, d = http("GET", "/api/rag/compare?query=" + q)
        if code != 200:
            return False, "HTTP %s" % code
        emb = (d.get("embedding") or {})
        ok = (len(d.get("bm25_top5") or []) > 0 and len(d.get("vector_top5") or []) > 0
              and len(d.get("hybrid_top5") or []) > 0)
        return ok, "mode=%s provider=%s 语义=%s：bm25=%d 条 / 向量=%d 条 / 融合=%d 条" % (
            d.get("mode"), emb.get("provider"), emb.get("semantic"),
            len(d.get("bm25_top5") or []), len(d.get("vector_top5") or []), len(d.get("hybrid_top5") or []))
    add("RAG 双路召回对比接口", rag_compare)

    def rag_guard():
        # 防幻觉底线：两路都没过门槛时必须返回空，模型才会说"没检索到"
        q = urllib.parse.quote("你们公司在哪个城市上市")
        code, d = http("GET", "/api/rag/compare?query=" + q)
        if code != 200:
            return False, "HTTP %s" % code
        hybrid_empty = len(d.get("hybrid_top5") or []) == 0
        gate = "%s / %s" % (d.get("bm25_gate"), d.get("vector_gate"))
        return hybrid_empty, "融合结果 %d 条（应为 0），门槛：%s" % (len(d.get("hybrid_top5") or []), gate)
    add("RAG 双路门槛：无关问题不返回片段", rag_guard)

    def mcp():
        code, d = http("GET", "/api/health")
        ready = bool((d.get("mcp") or {}).get("ready"))
        tools = (d.get("mcp") or {}).get("tools") or []
        return ready and "track_waybill" in tools, "MCP ready=%s tools=%s" % (ready, tools)
    add("MCP Server 连接与工具发现", mcp)

    return out


# ------------------------------------------------------------------ 主流程

def main():
    proc = ensure_server()
    health = http("GET", "/api/health")[1] or {}
    if health.get("agentMode") != "llm" or not health.get("llmConfigured"):
        raise SystemExit("当前服务不是真实大模型模式（agentMode=%s, configured=%s），请检查 application.yml 里的 LLM_API_KEY"
                         % (health.get("agentMode"), health.get("llmConfigured")))
    print("· 模型：%s（%s）" % (health.get("llmModel"), health.get("agentMode")))

    print("· 重置数据库到种子状态")
    code, reset = http("POST", "/api/test/reset", timeout=60)
    if code != 200:
        raise SystemExit("重置失败：%s" % reset)
    print("  订单 %s / 政策 %s / 样本 %s" % (reset["orders"], reset["policies"], reset["testCases"]))

    code, cases = http("GET", "/api/test/cases")
    results = []

    t0 = time.time()
    print("· 开始跑 %d 条对话样本（全部走真实大模型，每条 1~3 次 API 请求）" % len(cases))
    for i, c in enumerate(cases, 1):
        chk = json.loads(c["db_check"] or "{}")
        keywords = json.loads(c["expect_keywords"] or "[]")
        before = snapshot(chk)
        code, resp = chat("e2e-%s-%s" % (c["scene"], c["id"]), c["input_text"], scene=c["scene"])
        resp = resp or {}
        reply = resp.get("reply", "")
        tool_ok, tool_detail = check_tool(c["expect_tool"], resp.get("steps"))
        kw_ok, kw_detail = check_keywords(keywords, reply)
        db_ok, db_detail = check_db(chk, before)
        ok = bool(code == 200 and resp.get("ok") and tool_ok and kw_ok and db_ok)
        detail = " | ".join([tool_detail if not tool_ok else "工具OK",
                             kw_detail if not kw_ok else "关键词OK",
                             db_detail if not db_ok else "数据库OK"])
        results.append({
            "id": c["id"], "scene": c["scene"], "input": c["input_text"],
            "expect_tool": c["expect_tool"], "ok": ok, "detail": detail,
            "reply": reply, "intent": resp.get("intent"), "latency_ms": resp.get("latencyMs"),
            "steps": [{"tool": s.get("tool"), "ok": s.get("ok")} for s in (resp.get("steps") or [])],
        })
        http("POST", "/api/test/cases/%s/result" % c["id"], {"pass": ok, "reply": reply[:380]})
        sys.stdout.write("." if ok else "x")
        sys.stdout.flush()
    print("\n  (%d 条样本耗时 %.1f 秒)" % (len(cases), time.time() - t0))

    print("· 基础功能用例")
    basics = basic_cases()

    fails = [r for r in results if not r["ok"]]
    basic_fails = [b for b in basics if not b["ok"]]

    total = len(results) + len(basics)
    passed = total - len(fails) - len(basic_fails)

    print("\n================ 结果 ================")
    print("对话样本 %d：通过 %d，失败 %d" % (len(results), len(results) - len(fails), len(fails)))
    print("基础功能 %d：通过 %d，失败 %d" % (len(basics), len(basics) - len(basic_fails), len(basic_fails)))
    print("合计 %d / %d 通过（%.1f%%）" % (passed, total, passed * 100.0 / total))

    if fails:
        print("\n---- 失败样本明细 ----")
        for f in fails:
            print("[#%s %s] %s" % (f["id"], f["scene"], f["input"]))
            print("    判定：%s" % f["detail"])
            print("    意图：%s  工具：%s" % (f["intent"], f["steps"]))
            print("    回复：%s" % f["reply"].replace("\n", " ⏎ ")[:300])
    if basic_fails:
        print("\n---- 基础用例失败 ----")
        for b in basic_fails:
            print("[%s] %s" % (b["name"], b["detail"]))

    report = {
        "time": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
        "mode": "llm", "model": health.get("llmModel"),
        "total": total, "passed": passed,
        "chat_cases": results, "basic_cases": basics,
    }
    with open(REPORT_JSON, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)

    lines = ["# 端到端测试报告", "", "- 时间：%s" % report["time"],
             "- 思考模式：真实大模型 %s（无离线规则）" % report["model"],
             "- 合计：%d / %d 通过（%.1f%%）" % (passed, total, passed * 100.0 / total),
             "- 对话样本：%d 条，失败 %d" % (len(results), len(fails)),
             "- 基础功能：%d 项，失败 %d" % (len(basics), len(basic_fails)), ""]
    if fails:
        lines += ["## 失败样本", "", "| # | 端 | 输入 | 判定 |", "|---|---|---|---|"]
        for f in fails:
            lines.append("| %s | %s | %s | %s |" % (f["id"], f["scene"], f["input"], f["detail"].replace("|", "/")))
    if basic_fails:
        lines += ["", "## 失败的基础用例", ""]
        for b in basic_fails:
            lines.append("- **%s**：%s" % (b["name"], b["detail"]))
    if not fails and not basic_fails:
        lines.append("全部通过。")
    with open(REPORT_MD, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")

    print("\n报告已写入：%s" % REPORT_MD)
    return 0 if (not fails and not basic_fails) else 1


if __name__ == "__main__":
    sys.exit(main())
