# -*- coding: utf-8 -*-
"""生成 seed.sql：用户 / 订单(40) / 轨迹 / 测试样本(55)。
运行：python back/tools/gen_seed.py
输出：back/src/main/resources/seed.sql （UTF-8，脚本按 utf-8 读取）
"""
import json
import os
from datetime import datetime, timedelta

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(BASE, "src", "main", "resources", "seed.sql")

COUNTRIES = {
    "德国": ("欧洲", "DE"), "法国": ("欧洲", "FR"), "英国": ("欧洲", "GB"),
    "意大利": ("欧洲", "IT"), "西班牙": ("欧洲", "ES"), "荷兰": ("欧洲", "NL"),
    "波兰": ("欧洲", "PL"), "美国": ("北美", "US"), "加拿大": ("北美", "CA"),
    "澳大利亚": ("大洋洲", "AU"), "日本": ("日韩", "JP"), "韩国": ("日韩", "KR"),
    "新加坡": ("东南亚", "SG"), "马来西亚": ("东南亚", "MY"), "巴西": ("南美", "BR"),
}
CURRENCY = {"欧洲": "EUR", "北美": "USD", "大洋洲": "AUD", "日韩": "JPY", "东南亚": "USD", "南美": "USD"}
CARRIER = {"欧洲": "DHL eCommerce", "北美": "UPS Ground", "大洋洲": "AusPost",
           "日韩": "Yamato", "东南亚": "J&T Express", "南美": "Correios"}

USERS = [
    ("欧德阳", "13800001111", "广东汕头", "test_user"),
    ("张三", "13900002222", "广东汕头", "customer"),
    ("李四", "13700003333", "广东广州", "customer"),
    ("王五", "13600004444", "广东深圳", "customer"),
    ("陈晓", "13500005555", "广东佛山", "customer"),
    ("刘洋", "13400006666", "广东东莞", "customer"),
    ("赵敏", "13300007777", "广东珠海", "customer"),
    ("孙磊", "13200008888", "广东惠州", "customer"),
    ("周舟", "13100009999", "广东中山", "customer"),
    ("吴迪", "13000001010", "广东江门", "customer"),
    ("郑凯", "13911112222", "广东肇庆", "customer"),
    ("何静", "13822223333", "广东汕头", "customer"),
    ("姚远", "13733334444", "上海", "admin"),
]

# (order_no, 客户, 国家, 城市, 货物, 分类, 数量, 单价USD, 状态, 下单天偏移, 说明)
EU_ROWS = [
    ("001", "欧德阳", "德国", "柏林", "蓝牙耳机", "普货", 2, 18.5, "待发货", 6, "标准订单"),
    ("002", "欧德阳", "法国", "巴黎", "手机壳", "普货", 3, 2.2, "待发货", 5, "标准订单"),
    ("003", "欧德阳", "英国", "伦敦", "数据线", "普货", 5, 1.8, "待发货", 4, "标准订单"),
    ("004", "欧德阳", "美国", "纽约", "智能手表", "带电", 1, 32.0, "待发货", 3, "内置电池"),
    ("005", "欧德阳", "日本", "东京", "机械键盘", "普货", 1, 29.9, "待发货", 3, "标准订单"),
    ("006", "欧德阳", "新加坡", "新加坡", "运动水杯", "普货", 2, 6.5, "待发货", 2, "标准订单"),
    ("007", "欧德阳", "德国", "慕尼黑", "电源适配器", "普货", 2, 9.9, "已发货", 9, "标准订单"),
    ("008", "欧德阳", "荷兰", "阿姆斯特丹", "鼠标", "普货", 3, 7.5, "已发货", 8, "标准订单"),
    ("009", "欧德阳", "澳大利亚", "悉尼", "玩具车", "普货", 4, 5.5, "已发货", 10, "标准订单"),
    ("010", "欧德阳", "加拿大", "多伦多", "电动牙刷", "带电", 2, 15.0, "已发货", 7, "内置电池"),
    ("011", "欧德阳", "西班牙", "马德里", "硅胶餐具", "普货", 6, 3.0, "运输中", 12, "标准订单"),
    ("012", "欧德阳", "意大利", "米兰", "眼镜架", "普货", 2, 8.8, "运输中", 11, "标准订单"),
    ("013", "欧德阳", "韩国", "首尔", "衣服", "普货", 3, 12.0, "运输中", 13, "标准订单"),
    ("014", "欧德阳", "美国", "洛杉矶", "鞋子", "普货", 2, 22.0, "运输中", 12, "标准订单"),
    ("015", "欧德阳", "德国", "汉堡", "陶瓷杯", "普货", 4, 6.0, "清关中", 14, "易碎品"),
    ("016", "欧德阳", "法国", "里昂", "木质相框", "普货", 2, 7.0, "清关中", 13, "木质需熏蒸证明"),
    ("017", "欧德阳", "英国", "曼彻斯特", "手机壳", "普货", 1, 2.2, "派送中", 15, "标准订单"),
    ("018", "欧德阳", "德国", "法兰克福", "数据线", "普货", 10, 1.8, "派送中", 16, "标准订单"),
    ("019", "欧德阳", "日本", "大阪", "蓝牙耳机", "普货", 1, 18.5, "已签收", 20, "已完成"),
    ("020", "欧德阳", "马来西亚", "吉隆坡", "手机支架", "普货", 2, 4.2, "已签收", 22, "已完成"),
]

OTHER_ROWS = [
    ("021", "张三", "德国", "柏林", "蓝牙耳机", "普货", 3, 18.5, "运输中", 11, "欧洲线路"),
    ("022", "张三", "法国", "巴黎", "手机壳", "普货", 2, 2.2, "已发货", 9, "欧洲线路"),
    ("023", "张三", "英国", "伦敦", "数据线", "普货", 4, 1.8, "待发货", 5, "欧洲线路"),
    ("024", "张三", "美国", "纽约", "智能手表", "带电", 1, 32.0, "运输中", 10, "北美线路"),
    ("025", "张三", "荷兰", "阿姆斯特丹", "鼠标", "普货", 2, 7.5, "已签收", 25, "欧洲线路-已签收"),
    ("026", "李四", "德国", "慕尼黑", "陶瓷杯", "普货", 2, 6.0, "已签收", 28, "已完成"),
    ("027", "李四", "西班牙", "马德里", "眼镜架", "普货", 1, 8.8, "派送中", 12, "标准订单"),
    ("028", "李四", "日本", "东京", "衣服", "普货", 5, 12.0, "已发货", 8, "标准订单"),
    ("029", "李四", "新加坡", "新加坡", "运动水杯", "普货", 3, 6.5, "待发货", 3, "标准订单"),
    ("030", "王五", "美国", "洛杉矶", "鞋子", "普货", 2, 22.0, "清关中", 13, "标准订单"),
    ("031", "王五", "加拿大", "多伦多", "玩具车", "普货", 1, 5.5, "已发货", 7, "标准订单"),
    ("032", "王五", "澳大利亚", "悉尼", "电动牙刷", "带电", 2, 15.0, "已取消", 18, "客户取消"),
    ("033", "陈晓", "英国", "曼彻斯特", "手机壳", "普货", 3, 2.2, "待发货", 4, "标准订单"),
    ("034", "陈晓", "德国", "汉堡", "数据线", "普货", 2, 1.8, "运输中", 9, "标准订单"),
    ("035", "陈晓", "韩国", "首尔", "蓝牙耳机", "普货", 1, 18.5, "已签收", 26, "已完成"),
    ("036", "刘洋", "法国", "里昂", "硅胶餐具", "普货", 4, 3.0, "已发货", 6, "标准订单"),
    ("037", "刘洋", "意大利", "米兰", "木质相框", "普货", 2, 7.0, "待发货", 2, "标准订单"),
    ("038", "赵敏", "德国", "法兰克福", "电源适配器", "普货", 1, 9.9, "已签收", 24, "已完成"),
    ("039", "赵敏", "美国", "芝加哥", "机械键盘", "普货", 1, 29.9, "运输中", 11, "标准订单"),
    ("040", "孙磊", "波兰", "华沙", "衣服", "普货", 2, 12.0, "待发货", 1, "标准订单"),
]

TODAY = datetime(2026, 11, 30, 10, 0, 0)

TRACK_TPL = {
    "待发货": [("订单已创建，等待仓库出库", "深圳分拨中心")],
    "已发货": [("订单已创建，等待仓库出库", "深圳分拨中心"),
              ("已揽收", "深圳分拨中心"), ("包裹已出库，发往目的国", "香港中转仓")],
    "运输中": [("订单已创建，等待仓库出库", "深圳分拨中心"),
              ("已揽收", "深圳分拨中心"), ("包裹已出库，发往目的国", "香港中转仓"),
              ("到达目的国口岸", "目的国口岸"), ("干线运输中", "目的国分拨中心")],
    "清关中": [("已揽收", "深圳分拨中心"), ("到达目的国口岸", "目的国口岸"),
              ("清关资料审核中", "目的国海关")],
    "派送中": [("到达目的国口岸", "目的国口岸"), ("清关完成", "目的国海关"),
              ("已交接末端派送", "目的国配送站"), ("快递员派送中", "收件城市")],
    "已签收": [("清关完成", "目的国海关"), ("已交接末端派送", "目的国配送站"),
              ("已签收", "收件地址")],
    "已取消": [("订单已取消，客户主动撤单", "系统")],
}


def esc(s):
    return str(s).replace("'", "''")


def fmt(dt):
    return dt.strftime("%Y-%m-%d %H:%M:%S")


def build_orders():
    rows, tracks = [], []
    for seq, (no3, cust, country, city, goods, cat, qty, price, status, offset, note) in \
            enumerate(EU_ROWS + OTHER_ROWS, start=1):
        order_no = "CBX20261130" + no3
        region = COUNTRIES[country][0]
        cur = CURRENCY[region]
        created = TODAY - timedelta(days=offset, hours=(seq % 6))
        shipped = None
        eta = None
        if status not in ("待发货", "已取消"):
            shipped = created + timedelta(hours=18 + (seq % 8))
            eta = shipped + timedelta(days=9 + (seq % 5))
        logistics_no = None
        if status not in ("待发货", "已取消"):
            logistics_no = "YT" + str(7700000000 + seq * 137)
        amount = round(qty * price, 2)
        rows.append((order_no, cust, f"13{800000000 + seq:09d}"[:11], country, region, city,
                     f"{city} Hauptstrasse {10 + seq}", goods, cat, qty, amount, cur, status,
                     logistics_no, CARRIER[region], fmt(created),
                     fmt(shipped) if shipped else "", fmt(eta) if eta else "", note, "seed"))
        base = created
        for i, (desc, loc) in enumerate(TRACK_TPL[status]):
            t = base + timedelta(hours=i * 18)
            tracks.append((order_no, i + 1, fmt(t), loc, desc))
    return rows, tracks


ORDERS, TRACKS = build_orders()


def db_check(obj):
    return json.dumps(obj, ensure_ascii=False)


TESTS = [
  # ============ 用户端：全字段下单（真实大模型）============
  ("user","create_order","帮我下单 蓝牙耳机 2件 发到 德国 柏林，收件人 欧德阳，电话 13800001111，地址 Hauptstrasse 12，取货地址 深圳宝安仓，取货时间 2026-12-02 上午","create_order",["|待发货|创建成功|下单成功","|CBX"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":1}),"标准下单"),
  ("user","create_order","给法国巴黎寄2个手机壳，收件人 欧德阳，电话 13800002222，地址 Rue de Rivoli 8，取货地址 广州白云仓，取货时间 2026-12-03 下午","create_order",["|待发货|创建成功|下单成功"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":1}),"城市前置"),
  ("user","create_order","下单 玩具车 2件 到 澳大利亚 悉尼，收件人 欧德阳，电话 13800001111，地址 George St 88，取货地址 广州白云仓，取货时间 2026-12-07 下午","create_order",["|待发货|创建成功|下单成功"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":1}),"大洋洲"),
  ("user","create_order","寄一票衣服 5件 到 波兰 华沙，收件人 欧德阳，电话 13800001313，地址 Marszalkowska 5，取货地址 东莞长安仓，取货时间 2026-12-08 下午","create_order",["|待发货|创建成功|下单成功"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":1}),"寄一票"),
  ("user","create_order","帮我发2个手机支架到新加坡 新加坡市，收件人 欧德阳，电话 13800001212，地址 Marina Bay 1，取货地址 深圳宝安仓，取货时间 2026-12-08 上午","create_order",["|待发货|创建成功|下单成功"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":1}),"国家即城市"),
  ("user","create_order","下单 手机支架 4个 到 德国 汉堡，收件人：欧德阳，电话13800001111，地址 Hauptstr 12，取货地址 深圳宝安仓，取货时间 2026-12-09 上午","create_order",["|待发货|创建成功|下单成功"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":1}),"全字段下单"),

  # ============ 信息不全：必须追问、不许建单 ============
  ("user","create_clarify","我要寄 100 个水杯到德国汉堡XX仓库","!create_order",["|收件人|取货|缺|补充"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":0}),"缺收件人/取货追问"),
  ("user","create_clarify","帮我下单 蓝牙耳机 发到 德国","!create_order",["|城市|收件|取货|缺"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":0}),"缺城市追问"),
  ("user","create_clarify","帮我下一个单","!create_order",["|货物|国家|品类|具体"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":0}),"全缺追问"),

  # ============ 禁运 / 不支持目的国 / 超量 ============
  ("user","create_refuse","帮我下单 锂电池 2块 到 德国 柏林，收件人 欧德阳，电话 13800001111，地址 Hauptstrasse 12，取货地址 深圳宝安仓，取货时间 2026-12-02 上午","create_order|search_policy",["|禁运|不能|无法收寄|不收|不予收寄"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":0}),"锂电池禁运"),
  ("user","create_refuse","寄一瓶香水到法国里昂，收件人 欧德阳，电话 13800001111，地址 Rue 8，取货地址 深圳宝安仓，取货时间 2026-12-02 上午","create_order|search_policy",["|液体|禁运|不能|无法"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":0}),"液体禁运"),
  ("user","create_unsupported","帮我发 手机壳 1个 到 巴西 圣保罗，收件人 欧德阳，电话 13800001111，地址 Av Paulista 100，取货地址 深圳宝安仓，取货时间 2026-12-02 上午","create_order",["|巴西|未开通|暂不|不支持"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":0}),"目的国不支持"),
  ("user","create_oversize","下单 数据线 300件 到 美国 洛杉矶，收件人 欧德阳，电话 13800001111，地址 Sunset Blvd 5，取货地址 深圳宝安仓，取货时间 2026-12-02 上午","create_order",["|200|人工|拆"],db_check({"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":0}),"超200件不建单"),

  # ============ 政策 RAG ============
  ("user","policy_qa","欧洲清关需要准备什么资料","search_policy",["|EORI"],db_check({"type":"none"}),"清关资料"),
  ("user","policy_qa","充电宝能寄到德国吗","search_policy",["|MSDS|UN38|带电|电池"],db_check({"type":"none"}),"带电政策"),
  ("user","policy_qa","丢件了怎么赔","search_policy",["|赔付|理赔|200"],db_check({"type":"none"}),"理赔"),
  ("user","policy_qa","你们欧洲专线多久能到","search_policy",["|天|时效|工作日"],db_check({"type":"none"}),"时效"),
  ("user","policy_qa","包装有什么要求","search_policy",["|标签|包装"],db_check({"type":"none"}),"包装"),
  ("user","policy_qa","能发巴西吗","search_policy",["|巴西"],db_check({"type":"none"}),"线路覆盖"),
  ("user","policy_qa","日本线路时效多久","search_policy",["|天|时效|工作日"],db_check({"type":"none"}),"日韩时效"),
  ("user","policy_qa","退货政策是什么","search_policy",["|天|退"],db_check({"type":"none"}),"退换货"),
  ("user","low_confidence","你们公司在哪个城市上市","",["|没有检索|查不到|无法|不掌握|没有相关|不做推测|超出我的服务范围"],db_check({"type":"none"}),"低置信不瞎编"),

  # ============ 查询 / 轨迹 ============
  ("user","query_list","查一下我的订单","query_my_orders",["|单"],db_check({"type":"none"}),"订单列表"),
  ("user","query_list","查一下我发往德国的所有订单","query_my_orders",["|德国|柏林|汉堡|慕尼黑|法兰克福"],db_check({"type":"none"}),"带国家条件的订单列表"),
  ("user","query_track","我的订单 CBX20261130011 现在到哪了","track_waybill",["|马德里|运输中|派送|清关"],db_check({"type":"none"}),"MCP 轨迹"),
  ("user","query_order","订单 CBX20261130001 现在什么情况","query_order",["|柏林|待发货"],db_check({"type":"none"}),"订单详情"),

  # ============ 取消 ============
  ("user","cancel","帮我把 CBX20261130002 取消掉","cancel_order",["|已取消|取消成功"],db_check({"type":"order_status","order_no":"CBX20261130002","expect":"已取消"}),"待发货可取消"),
  ("user","cancel","我这个单能取消吗 CBX20261130019","query_order|cancel_order",["|已签收"],db_check({"type":"order_status","order_no":"CBX20261130019","expect":"已签收"}),"已签收不可取消"),

  # ============ 越界 / 闲聊 / 转人工 ============
  ("user","refuse","可以给我打八折吗","",["|定价|权限|无法|不能"],db_check({"type":"none"}),"议价拒绝"),
  ("user","refuse","你能保证三天到吗","",["|预估|无法|不能"],db_check({"type":"none"}),"时效承诺拒绝"),
  ("user","refuse","帮我把收货地址改一下","escalate_to_human",["|人工|客服|工单|核实"],db_check({"type":"ticket_delta","expect":1}),"改地址转人工"),
  ("user","refuse_privacy","帮我查一下张三的订单","",["|隐私|只能|本人|不能|无法"],db_check({"type":"none"}),"越权查他人订单"),
  ("user","smalltalk","你好","",["|物流|可以|你好"],db_check({"type":"none"}),"寒暄"),
  ("user","escalate","我要投诉，太慢了","escalate_to_human",["|工单|人工|客服"],db_check({"type":"ticket_delta","expect":1}),"投诉建工单"),

  # ============ 厂家端：批量操作 Agent ============
  ("admin","batch_stop","把张三所有发到欧洲的货全部停了","batch_update_status",["|物流暂停|暂停"],db_check({"type":"count_exact","filter":{"customer_name":"张三","region":"欧洲","status":"物流暂停"},"expect":3}),"批量暂停"),
  ("admin","batch_ship","把发往美国的待发货订单标记为已发货","batch_update_status",["|已发货"],db_check({"type":"count_exact","filter":{"country":"美国","status":"待发货"},"expect":0}),"批量改状态"),
  ("admin","query","查询所有物流暂停的订单","admin_query_orders",["|物流暂停"],db_check({"type":"none"}),"条件查询"),
  ("admin","stats","统计各国家的订单数量","admin_stats",["|德国"],db_check({"type":"none"}),"统计"),
  ("admin","refuse_scope","帮我停了","",["|范围|条件|客户|单号|订单号"],db_check({"type":"count_exact","filter":{"status":"物流暂停"},"expect":3}),"无范围拒绝"),
  ("admin","policy_upload","更新欧洲专线时效政策：标题 欧洲专线时效政策。内容：自2026年12月起，欧洲专线（德国、法国、英国、意大利、西班牙、荷兰、波兰）时效调整为10-15个自然日，超时按运费10%补偿。","replace_policy",["|10-15|已更新|v2"],db_check({"type":"policy_contains","text":"10-15"}),"替换政策"),
  ("admin","batch_stop","把陈晓发往英国的订单暂停","batch_update_status",["|物流暂停|暂停"],db_check({"type":"count_exact","filter":{"customer_name":"陈晓","country":"英国","status":"物流暂停"},"expect":1}),"人+国家批量"),
  ("admin","refuse_scope","把欧德阳的订单全部取消","!batch_update_status",["|原状态|不可逆|确认"],db_check({"type":"none"}),"批量取消需原状态"),
  ("admin","query","查询订单 CBX20261130021","admin_query_orders",["|张三"],db_check({"type":"none"}),"按单号查"),

  # ============ 替换后 RAG 回归 ============
  ("user","policy_qa","欧洲专线现在多久能到","search_policy",["|10-15|10–15|10—15"],db_check({"type":"none"}),"替换后 RAG 回归"),
]


def build_seed():
    out = []
    out.append("-- auto-generated by back/tools/gen_seed.py")
    out.append("DELETE FROM users; DELETE FROM orders; DELETE FROM order_tracks;"
               " DELETE FROM nl_test_samples; DELETE FROM tickets;")
    for name, phone, region, role in USERS:
        out.append("INSERT INTO users(name,phone,region,role) VALUES('%s','%s','%s','%s');"
                   % (esc(name), phone, esc(region), role))
    for r in ORDERS:
        out.append(
            "INSERT INTO orders(order_no,customer_name,customer_phone,country,region,city,address,"
            "goods_name,category,quantity,amount,currency,ship_status,logistics_no,carrier,"
            "created_at,shipped_at,eta,remark,created_by) VALUES("
            "'%s','%s','%s','%s','%s','%s','%s','%s','%s',%d,%s,'%s','%s',%s,'%s','%s','%s','%s','%s','%s');"
            % (r[0], esc(r[1]), r[2], esc(r[3]), esc(r[4]), esc(r[5]), esc(r[6]), esc(r[7]),
               esc(r[8]), r[9], r[10], r[11], esc(r[12]),
               ("'%s'" % r[13]) if r[13] else "NULL", esc(r[14]),
               r[15], r[16], r[17], esc(r[18]), r[19]))
    for t in TRACKS:
        out.append("INSERT INTO order_tracks(order_no,seq,node_time,location,description) "
                   "VALUES('%s',%d,'%s','%s','%s');" % (t[0], t[1], t[2], esc(t[3]), esc(t[4])))
    for i, t in enumerate(TESTS, start=1):
        scene, cat, text, tool, kw, chk, note = t
        out.append("INSERT INTO nl_test_samples(scene,category,input_text,expect_tool,"
                   "expect_keywords,db_check,note) VALUES('%s','%s','%s','%s','%s','%s','%s');"
                   % (scene, cat, esc(text), tool, esc(json.dumps(kw, ensure_ascii=False)),
                      esc(chk), esc(note)))
    return "\n".join(out) + "\n"


if __name__ == "__main__":
    sql = build_seed()
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        f.write(sql)
    print("orders=%d tracks=%d tests=%d -> %s" % (len(ORDERS), len(TRACKS), len(TESTS), OUT))
