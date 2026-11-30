# -*- coding: utf-8 -*-
"""
最小可用的 MCP Server（stdio 传输，JSON-RPC 2.0，一行一条消息）。

它独立于 Java 进程运行，只暴露一个「运单轨迹查询」工具，
Java 端通过 MCP Client 以子进程方式拉起并握手调用 —— 这就是 MCP 的核心价值：
工具实现方与 Agent 运行方解耦，可以被任意 MCP 客户端复用（比如 Claude Desktop、Cursor）。

启动：python waybill_mcp_server.py <sqlite路径>
"""
import json
import os
import sqlite3
import sys

PROTOCOL_VERSION = "2025-06-18"

TOOLS = [
    {
        "name": "track_waybill",
        "description": "根据运单号查询跨境包裹的最新轨迹节点、承运商与所属订单。",
        "inputSchema": {
            "type": "object",
            "properties": {"waybill_no": {"type": "string", "description": "运单号，例如 YT7700001507"}},
            "required": ["waybill_no"],
        },
    },
    {
        "name": "eta_quote",
        "description": "按目的国家给出该线路的预计时效区间（自然日）。",
        "inputSchema": {
            "type": "object",
            "properties": {"country": {"type": "string", "description": "目的国家，例如 德国"}},
            "required": ["country"],
        },
    },
]

ETA = {
    "德国": "8-12", "法国": "8-12", "英国": "8-12", "意大利": "8-12", "西班牙": "8-12",
    "荷兰": "8-12", "波兰": "9-13", "美国": "7-10", "加拿大": "9-13", "日本": "5-7",
    "韩国": "4-6", "新加坡": "5-7", "马来西亚": "5-7", "澳大利亚": "7-11",
}

DB_PATH = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..", "logistics.db")


def db():
    conn = sqlite3.connect("file:%s?mode=ro" % os.path.abspath(DB_PATH), uri=True, timeout=5)
    conn.row_factory = sqlite3.Row
    return conn


def track(waybill_no):
    with db() as conn:
        order = conn.execute(
            "select order_no,country,city,ship_status,carrier,eta,customer_name from orders where logistics_no=?",
            (waybill_no,)).fetchone()
        if order is None:
            return {"found": False, "waybill_no": waybill_no, "message": "运单号不存在"}
        rows = conn.execute(
            "select seq,node_time,location,description from order_tracks where order_no=? order by seq desc limit 3",
            (order["order_no"],)).fetchall()
        return {
            "found": True,
            "waybill_no": waybill_no,
            "order_no": order["order_no"],
            "country": order["country"],
            "city": order["city"],
            "status": order["ship_status"],
            "carrier": order["carrier"],
            "eta": order["eta"],
            "tracks": [dict(r) for r in rows],
        }


def call_tool(name, args):
    if name == "track_waybill":
        data = track(args.get("waybill_no", ""))
    elif name == "eta_quote":
        country = args.get("country", "")
        data = {"country": country, "eta": ETA.get(country, "未知线路")}
    else:
        raise ValueError("unknown tool: %s" % name)
    return {"content": [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}], "isError": False}


def handle(msg):
    method = msg.get("method")
    mid = msg.get("id")
    params = msg.get("params") or {}

    if method == "initialize":
        return {"jsonrpc": "2.0", "id": mid, "result": {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": {"tools": {"listChanged": False}},
            "serverInfo": {"name": "waybill-mcp", "version": "1.0.0"},
        }}
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": mid, "result": {"tools": TOOLS}}
    if method == "tools/call":
        try:
            return {"jsonrpc": "2.0", "id": mid,
                    "result": call_tool(params.get("name"), params.get("arguments") or {})}
        except Exception as e:  # noqa
            return {"jsonrpc": "2.0", "id": mid,
                    "error": {"code": -32000, "message": str(e)}}
    if method == "ping":
        return {"jsonrpc": "2.0", "id": mid, "result": {}}
    if mid is None:  # notifications（如 notifications/initialized）不需要回包
        return None
    return {"jsonrpc": "2.0", "id": mid, "error": {"code": -32601, "message": "method not found"}}


def main():
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except Exception:
            continue
        resp = handle(msg)
        if resp is None:
            continue
        sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
        sys.stdout.flush()


if __name__ == "__main__":
    main()
