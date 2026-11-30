package com.demo.logistics.agent.tools;

import com.demo.logistics.agent.Catalog;
import com.demo.logistics.agent.Tool;
import com.demo.logistics.agent.ToolRegistry;
import com.demo.logistics.config.AppProperties;
import com.demo.logistics.db.OrdersFilter;
import com.demo.logistics.db.Repo;
import com.demo.logistics.rag.PolicyIndex;
import com.demo.logistics.rag.PolicyService;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static com.demo.logistics.agent.Tool.param;
import static com.demo.logistics.agent.Tool.props;
import static com.demo.logistics.agent.Tool.schema;

/** 用户端工具：查单、查我的订单、下单（含合规确认）、取消、转人工。 */
@Component
public class UserTools {

    private final Repo repo;
    private final ToolRegistry registry;
    private final AppProperties props;
    private final PolicyService policyService;

    /** 待确认合规的下单草稿：create_order 生成 draft_id，confirm_order 才真正落库。 */
    private final Map<String, Map<String, Object>> pendingOrders = new ConcurrentHashMap<>();
    private final AtomicLong draftSeq = new AtomicLong();

    public UserTools(Repo repo, ToolRegistry registry, AppProperties props, PolicyService policyService) {
        this.repo = repo;
        this.registry = registry;
        this.props = props;
        this.policyService = policyService;
    }

    @PostConstruct
    public void register() {
        registry.register(new Tool("query_order",
                "按订单号查询当前登录用户欧德阳自己的订单详情（状态、货物、目的国、运单、预计送达）。只允许查本人订单。",
                schema(props("order_no", param("string", "订单号，例如 CBX20261130011")),
                        List.of("order_no")),
                this::queryOrder));

        registry.register(new Tool("query_my_orders",
                "列出当前登录用户欧德阳名下的订单，可选用目的国家过滤，并给出各状态数量统计。",
                schema(props(
                        "country", param("string", "目的国家，可选"),
                        "limit", param("integer", "返回最近多少单，默认 5")),
                        List.of()),
                this::queryMyOrders));

        registry.register(new Tool("create_order",
                "为当前登录用户创建一票跨境物流订单。必须收齐 9 项：goods/quantity/country/city/address/receiver/phone/"
                        + "pickup_address/pickup_time。缺项会返回 need_fields（列表），不要假装下单成功。"
                        + "食品接触类货物（水杯/陶瓷杯/餐具）会先返回 need_confirm + draft_id，用户确认后改用 confirm_order。",
                schema(props(
                        "goods", param("string", "货物名称，例如 蓝牙耳机"),
                        "quantity", param("integer", "数量"),
                        "country", param("string", "目的国家"),
                        "city", param("string", "目的城市"),
                        "address", param("string", "详细收件地址"),
                        "receiver", param("string", "收件人姓名或收件单位"),
                        "phone", param("string", "收件人联系电话"),
                        "pickup_address", param("string", "预约取货地址（揽收仓/工厂）"),
                        "pickup_time", param("string", "预约取货时间"),
                        "material", param("string", "材质，食品接触类货物填写，例如 304不锈钢")),
                        List.of("goods", "quantity", "country", "city")),
                this::createOrder));

        registry.register(new Tool("confirm_order",
                "用户已明确确认目的国合规要求后，用 create_order 返回的 draft_id 正式落库建单。"
                        + "只有用户表态同意（确认/同意/可以/请建单）时才调用；用户只是补充材质、还没表态时，应改用 create_order 带材质更新草稿。"
                        + "draft_id 可省略（省略时使用最近一版待确认草稿）。",
                schema(props(
                        "draft_id", param("string", "create_order 返回的 draft_id，可省略"),
                        "material", param("string", "确认时可补充材质")),
                        List.of()),
                this::confirmOrder));

        registry.register(new Tool("cancel_order",
                "取消一票待发货订单。已发货及之后的订单无法取消，只能走退换货流程。",
                schema(props("order_no", param("string", "订单号")), List.of("order_no")),
                this::cancelOrder));

        registry.register(new Tool("escalate_to_human",
                "当客户投诉、要求改地址或超出 Agent 权限时，创建人工工单并转人工客服。",
                schema(props("reason", param("string", "转人工原因")), List.of("reason")),
                this::escalate));
    }

    // ------------------------------------------------------------------

    private Object queryOrder(Map<String, Object> args) {
        String no = str(args, "order_no");
        Map<String, Object> o = no == null ? null : repo.order(no);
        Map<String, Object> out = new LinkedHashMap<>();
        if (o == null) {
            out.put("found", false);
            out.put("order_no", no);
            return out;
        }
        if (!props.getCurrentUser().equals(String.valueOf(o.get("customer_name")))) {
            throw new IllegalStateException("无权查看他人订单（涉及隐私）");
        }
        out.put("found", true);
        out.put("order_no", o.get("order_no"));
        out.put("goods_name", o.get("goods_name"));
        out.put("quantity", o.get("quantity"));
        out.put("country", o.get("country"));
        out.put("city", o.get("city"));
        out.put("status", o.get("ship_status"));
        out.put("carrier", o.get("carrier"));
        out.put("waybill_no", o.get("logistics_no"));
        out.put("eta", o.get("eta"));
        out.put("amount", o.get("amount"));
        out.put("currency", o.get("currency"));
        out.put("created_at", o.get("created_at"));
        out.put("receiver", o.get("receiver"));
        out.put("pickup_address", o.get("pickup_address"));
        out.put("pickup_time", o.get("pickup_time"));
        return out;
    }

    private Object queryMyOrders(Map<String, Object> args) {
        int limit = (int) num(args, "limit", 5);
        OrdersFilter f = OrdersFilter.of().customer(props.getCurrentUser());
        String country = str(args, "country");
        if (country != null) f.country(country);

        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (String s : Catalog.STATUSES) byStatus.put(s, 0L);
        for (Map<String, Object> r : repo.findOrders(f, 1000)) {
            byStatus.merge(String.valueOf(r.get("ship_status")), 1L, Long::sum);
        }

        List<Map<String, Object>> recent = new ArrayList<>();
        for (Map<String, Object> r : repo.findOrders(f, Math.max(1, limit))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("order_no", r.get("order_no"));
            m.put("goods_name", r.get("goods_name"));
            m.put("quantity", r.get("quantity"));
            m.put("country", r.get("country"));
            m.put("city", r.get("city"));
            m.put("status", r.get("ship_status"));
            recent.add(m);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", repo.countOrders(f));
        out.put("by_status", byStatus);
        out.put("recent", recent);
        return out;
    }

    private Object createOrder(Map<String, Object> args) {
        String goods = str(args, "goods");
        String country = str(args, "country");
        String city = str(args, "city");
        if (goods == null || country == null || city == null) {
            throw new IllegalArgumentException("货物、目的国家、目的城市不能为空");
        }

        List<String> missing = new ArrayList<>();
        if (str(args, "address") == null) missing.add("详细收件地址");
        if (str(args, "receiver") == null) missing.add("收件人/收件单位");
        if (str(args, "phone") == null) missing.add("联系电话");
        if (str(args, "pickup_address") == null) missing.add("取货地址");
        if (str(args, "pickup_time") == null) missing.add("预约取货时间");
        if (!missing.isEmpty()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "need_fields");
            out.put("missing", missing);
            out.put("hint", "还缺这些信息，先向用户追问，不要口头说已下单：" + String.join("、", missing));
            return out;
        }

        int qty = (int) num(args, "quantity", 1);
        if (qty > Catalog.MAX_QTY_PER_ORDER) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "over_limit");
            out.put("max", Catalog.MAX_QTY_PER_ORDER);
            out.put("hint", "单票超过 " + Catalog.MAX_QTY_PER_ORDER + " 件，需要转人工拆票，不能直接下单。");
            return out;
        }
        if (Catalog.BANNED_GOODS.contains(goods)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "banned");
            out.put("hint", goods + " 属于禁运/受限品类，不能收寄；可以先用 search_policy 说明依据，再建议换品类或转人工。");
            return out;
        }
        if (Catalog.UNSUPPORTED_COUNTRIES.contains(country)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "unsupported_country");
            out.put("hint", country + " 线路暂未开通，无法下单。");
            return out;
        }
        if ("充电宝".equals(goods) && qty > 2) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "banned");
            out.put("hint", "充电宝单票最多 2 件（100Wh 限制），超过需要拆票或转人工。");
            return out;
        }

        // 食品接触类：先给合规提示，等用户确认后再由 confirm_order 落库
        if (Catalog.NOTICE_GOODS.contains(goods)) {
            String query = goods + " " + country + " 食品接触材料 材质 标准 入境 检测报告";
            List<PolicyIndex.Hit> hits = policyService.search(query);
            if (!hits.isEmpty()) {
                PolicyIndex.Hit top = hits.get(0);
                String draftId = "D" + draftSeq.incrementAndGet();
                Map<String, Object> saved = new LinkedHashMap<>(args);
                saved.put("goods", goods);
                saved.put("country", country);
                saved.put("city", city);
                saved.put("quantity", qty);
                pendingOrders.put(draftId, saved);
                String excerpt = top.chunk().replaceAll("^#+\\s*", "").trim();
                if (excerpt.length() > 180) excerpt = excerpt.substring(0, 180) + "……";
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", "need_confirm");
                out.put("draft_id", draftId);
                out.put("title", top.title());
                out.put("doc_key", top.docKey());
                out.put("version", top.version());
                out.put("excerpt", excerpt);
                out.put("hint", "把这件合规要求告诉用户（引用出处），等用户明确确认后调用 confirm_order(draft_id=\"" + draftId + "\")，"
                        + "不要直接说已下单。");
                return out;
            }
        }

        return doCreate(args, qty);
    }

    private Object confirmOrder(Map<String, Object> args) {
        String draftId = str(args, "draft_id");
        Map<String, Object> saved = draftId == null ? null : pendingOrders.remove(draftId);
        if (saved == null) {
            // 容错：模型可能漏传或传错 draft_id，退回到最近一版仍待确认的草稿
            String latest = null;
            for (String key : pendingOrders.keySet()) {
                if (latest == null || draftNo(key) > draftNo(latest)) latest = key;
            }
            if (latest != null) {
                saved = pendingOrders.remove(latest);
                draftId = latest;
            }
        }
        if (saved == null) {
            throw new IllegalArgumentException("没有待确认的下单草稿，请让用户重新提供下单信息");
        }
        String material = str(args, "material");
        if (material != null) saved.put("material", material);
        int qty = (int) num(saved, "quantity", 1);
        Map<String, Object> out = new LinkedHashMap<>();
        Object created = doCreate(saved, qty);
        out.put("status", "created");
        out.put("draft_id", draftId);
        out.put("order", created);
        return out;
    }

    private long draftNo(String draftId) {
        try {
            return Long.parseLong(draftId.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return -1;
        }
    }

    private Object doCreate(Map<String, Object> args, int qty) {
        String goods = str(args, "goods");
        String country = str(args, "country");
        String city = str(args, "city");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("customer_name", props.getCurrentUser());
        row.put("customer_phone", str(args, "phone") == null ? "" : str(args, "phone"));
        row.put("country", country);
        row.put("region", Catalog.regionOf(country));
        row.put("city", city);
        row.put("address", str(args, "address") == null ? "" : str(args, "address"));
        row.put("goods_name", goods);
        row.put("category", Catalog.category(goods));
        row.put("quantity", qty);
        row.put("amount", Math.round(Catalog.price(goods) * qty * 100) / 100.0);
        row.put("currency", switch (Catalog.regionOf(country)) {
            case "欧洲" -> "EUR";
            case "日韩" -> "JPY";
            case "大洋洲" -> "AUD";
            default -> "USD";
        });
        row.put("receiver", str(args, "receiver") == null ? "" : str(args, "receiver"));
        row.put("pickup_address", str(args, "pickup_address") == null ? "" : str(args, "pickup_address"));
        row.put("pickup_time", str(args, "pickup_time") == null ? "" : str(args, "pickup_time"));
        row.put("material", str(args, "material") == null ? "" : str(args, "material"));
        row.put("remark", "agent 自然语言下单");
        row.put("created_by", "agent");
        String orderNo = repo.createOrder(row);

        Map<String, Object> out = new LinkedHashMap<>(row);
        out.put("status", "created");
        out.put("order_no", orderNo);
        out.put("ship_status", "待发货");
        return out;
    }

    private Object cancelOrder(Map<String, Object> args) {
        String no = str(args, "order_no");
        Map<String, Object> o = no == null ? null : repo.order(no);
        Map<String, Object> out = new LinkedHashMap<>();
        if (o == null) {
            out.put("ok", false);
            out.put("reason", "订单不存在");
            return out;
        }
        if (!props.getCurrentUser().equals(String.valueOf(o.get("customer_name")))) {
            out.put("ok", false);
            out.put("reason", "只能操作本人订单");
            return out;
        }
        String status = String.valueOf(o.get("ship_status"));
        boolean ok = repo.cancelOrder(no);
        out.put("ok", ok);
        out.put("order_no", no);
        out.put("status", status);
        out.put("reason", ok ? "" : "当前状态不可取消（只有待发货可取消，其余走拦截/退换货）");
        return out;
    }

    private Object escalate(Map<String, Object> args) {
        String reason = str(args, "reason") == null ? "客户请求人工" : str(args, "reason");
        long id = repo.addTicket(props.getCurrentUser(), reason, "user-agent");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ticket_id", id);
        out.put("customer", props.getCurrentUser());
        out.put("reason", reason);
        out.put("status", "待处理");
        return out;
    }

    // ------------------------------------------------------------------ 参数工具

    private String str(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() || "null".equals(s) ? null : s;
    }

    private double num(Map<String, Object> args, String key, double def) {
        Object v = args.get(key);
        if (v instanceof Number n) return n.doubleValue();
        if (v != null) {
            try {
                return Double.parseDouble(String.valueOf(v).trim());
            } catch (NumberFormatException ignore) {
            }
        }
        return def;
    }
}
