package com.demo.logistics.agent.tools;

import com.demo.logistics.agent.Catalog;
import com.demo.logistics.agent.Tool;
import com.demo.logistics.agent.ToolRegistry;
import com.demo.logistics.db.OrdersFilter;
import com.demo.logistics.db.Repo;
import com.demo.logistics.rag.PolicyService;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.demo.logistics.agent.Tool.param;
import static com.demo.logistics.agent.Tool.props;
import static com.demo.logistics.agent.Tool.schema;

/** 厂家后台工具：条件查询、统计、批量改状态、上传/替换政策。 */
@Component
public class AdminTools {

    private final Repo repo;
    private final PolicyService policyService;
    private final ToolRegistry registry;

    public AdminTools(Repo repo, PolicyService policyService, ToolRegistry registry) {
        this.repo = repo;
        this.policyService = policyService;
        this.registry = registry;
    }

    @PostConstruct
    public void register() {
        registry.register(new Tool("admin_query_orders",
                "运营端条件查询订单，可按客户、国家、区域、状态、货物、单号过滤。",
                schema(props(
                        "customer", param("string", "客户姓名，如 张三"),
                        "country", param("string", "目的国家"),
                        "region", param("string", "目的区域，如 欧洲"),
                        "status", param("string", "物流状态"),
                        "order_no", param("string", "订单号"),
                        "goods", param("string", "货物名称"),
                        "limit", param("integer", "最多返回条数")),
                        List.of()),
                this::queryOrders));

        registry.register(new Tool("admin_stats",
                "运营统计：订单总数、各物流状态数量、各目的国家数量。",
                schema(props(), List.of()),
                this::stats));

        registry.register(new Tool("batch_update_status",
                "批量修改订单物流状态，例如把某客户发往某区域的订单全部置为「物流暂停」。"
                        + "必须给出明确过滤条件（客户/国家/区域/货物/单号之一），不允许无范围全表修改。",
                schema(props(
                        "customer", param("string", "客户姓名"),
                        "country", param("string", "目的国家"),
                        "region", param("string", "目的区域"),
                        "goods", param("string", "货物名称"),
                        "from_status", param("string", "原状态，可省略（默认只动未完结订单）"),
                        "to_status", param("string", "目标状态，如 物流暂停")),
                        List.of("to_status")),
                this::batchUpdate));

        registry.register(new Tool("replace_policy",
                "上传或替换一篇物流政策文档，写入数据库并重建 RAG 索引。",
                schema(props(
                        "doc_key", param("string", "政策标识，如 policy-sla；不传则按标题推断"),
                        "title", param("string", "政策标题"),
                        "content", param("string", "政策全文（Markdown）")),
                        List.of("title", "content")),
                this::replacePolicy));
    }

    // ------------------------------------------------------------------

    private Object queryOrders(Map<String, Object> args) {
        OrdersFilter f = OrdersFilter.of()
                .orderNo(str(args, "order_no"))
                .customer(str(args, "customer"))
                .country(str(args, "country"))
                .region(str(args, "region"))
                .status(str(args, "status"))
                .goods(str(args, "goods"));
        int limit = (int) num(args, "limit", 20);
        List<Map<String, Object>> rows = repo.findOrders(f, limit);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", repo.countOrders(f));
        out.put("filter", f.describe());
        out.put("items", rows.stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("order_no", r.get("order_no"));
            m.put("customer", r.get("customer_name"));
            m.put("country", r.get("country"));
            m.put("city", r.get("city"));
            m.put("goods", r.get("goods_name"));
            m.put("quantity", r.get("quantity"));
            m.put("status", r.get("ship_status"));
            return m;
        }).toList());
        return out;
    }

    private Object stats(Map<String, Object> args) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", repo.countOrders(OrdersFilter.of()));
        out.put("by_status", repo.statusStats());
        out.put("by_country", repo.countryStats());
        return out;
    }

    private Object batchUpdate(Map<String, Object> args) {
        String toStatus = str(args, "to_status");
        if (toStatus == null || !Catalog.STATUSES.contains(toStatus)) {
            throw new IllegalArgumentException("目标状态不合法：" + toStatus);
        }
        OrdersFilter f = OrdersFilter.of()
                .orderNo(str(args, "order_no"))
                .customer(str(args, "customer"))
                .country(str(args, "country"))
                .region(str(args, "region"))
                .goods(str(args, "goods"));
        String from = str(args, "from_status");
        if ("已取消".equals(toStatus) && from == null) {
            throw new IllegalArgumentException("批量取消属于不可逆操作，必须指定 from_status（原状态，例如 待发货）");
        }
        if (from != null) {
            f.statusIn(List.of(from));
        } else {
            f.statusIn(Catalog.ACTIVE_STATUSES);
        }
        if (f.describe().equals("全部订单")) {
            throw new IllegalArgumentException("拒绝无范围的全表批量修改");
        }
        List<String> changed = repo.batchUpdate(f, toStatus);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", changed.size());
        out.put("order_nos", changed);
        out.put("filter", f.describe());
        out.put("target_status", toStatus);
        return out;
    }

    @SuppressWarnings("unchecked")
    private Object replacePolicy(Map<String, Object> args) {
        String title = str(args, "title");
        String content = str(args, "content");
        if (content == null || content.length() < 20) {
            throw new IllegalArgumentException("政策正文过短，至少 20 字");
        }
        String docKey = str(args, "doc_key");
        if (docKey == null) docKey = inferDocKey(title + "\n" + content);
        Map<String, Object> doc = policyService.replace(docKey, title, content, "admin-agent");
        int chunks = policyService.chunkCount();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("doc_key", docKey);
        out.put("title", title);
        out.put("version", doc.get("version"));
        out.put("chunks", chunks);
        out.put("updated_at", doc.get("updated_at"));
        out.put("excerpt", content.length() > 90 ? content.substring(0, 90) : content);
        return out;
    }

    static String inferDocKey(String text) {
        if (text.matches("(?s).*(时效|多久|自然日|延误).*")) return "policy-sla";
        if (text.matches("(?s).*(清关|EORI|关税|IOSS).*")) return "policy-eu-customs";
        if (text.matches("(?s).*(带电|电池|充电宝|UN38).*")) return "policy-battery";
        if (text.matches("(?s).*(液体|香水|化妆品|粉末).*")) return "policy-liquid";
        if (text.matches("(?s).*(退货|理赔|赔付|丢件|退换).*")) return "policy-return";
        if (text.matches("(?s).*(包装|标签|贴标).*")) return "policy-pack";
        return "policy-coverage";
    }

    private String str(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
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

    public List<String> allStatuses() { return new ArrayList<>(Catalog.STATUSES); }
}
