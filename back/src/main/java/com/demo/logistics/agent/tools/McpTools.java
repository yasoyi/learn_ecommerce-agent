package com.demo.logistics.agent.tools;

import com.demo.logistics.agent.Tool;
import com.demo.logistics.agent.ToolRegistry;
import com.demo.logistics.db.Repo;
import com.demo.logistics.mcp.McpClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轨迹查询工具 —— 唯一一个「跨进程」工具：
 * Java 侧只负责找到运单号，真正的查询由独立 MCP Server（Python）完成。
 */
@Component
public class McpTools {

    private static final Logger log = LoggerFactory.getLogger(McpTools.class);

    private final Repo repo;
    private final ToolRegistry registry;
    private final McpClient mcp;
    private final ObjectMapper mapper;

    public McpTools(Repo repo, ToolRegistry registry, McpClient mcp, ObjectMapper mapper) {
        this.repo = repo;
        this.registry = registry;
        this.mcp = mcp;
        this.mapper = mapper;
    }

    @PostConstruct
    public void register() {
        registry.register(new Tool("track_waybill",
                "查询某订单的最新物流轨迹。轨迹数据由独立的 MCP Server 提供（工具名 track_waybill）。",
                Tool.schema(Tool.props("order_no", Tool.param("string", "订单号")), List.of("order_no")),
                this::track));
    }

    @SuppressWarnings("unchecked")
    private Object track(Map<String, Object> args) {
        String orderNo = String.valueOf(args.getOrDefault("order_no", ""));
        Map<String, Object> o = repo.order(orderNo);
        Map<String, Object> out = new LinkedHashMap<>();
        if (o == null) {
            out.put("found", false);
            out.put("order_no", orderNo);
            return out;
        }
        out.put("found", true);
        out.put("order_no", orderNo);
        out.put("goods_name", o.get("goods_name"));
        out.put("quantity", o.get("quantity"));
        out.put("country", o.get("country"));
        out.put("city", o.get("city"));
        out.put("status", o.get("ship_status"));
        out.put("carrier", o.get("carrier"));
        out.put("waybill_no", o.get("logistics_no"));
        out.put("eta", o.get("eta"));

        Object waybill = o.get("logistics_no");
        if (waybill == null || String.valueOf(waybill).isBlank()) {
            out.put("source", "db");
            out.put("no_waybill", true);
            out.put("tracks", List.of());
            return out;
        }
        try {
            String text = mcp.callTool("track_waybill", Map.of("waybill_no", String.valueOf(waybill)));
            Map<String, Object> data = mapper.readValue(text, Map.class);
            out.put("source", "mcp");
            out.put("tracks", data.getOrDefault("tracks", List.of()));
            return out;
        } catch (Exception e) {
            log.warn("MCP 轨迹查询失败，回退数据库直查：{}", e.getMessage());
            out.put("source", "db-fallback");
            out.put("mcp_error", e.getMessage());
            out.put("tracks", repo.tracks(orderNo).stream()
                    .sorted((a, b) -> Integer.compare(
                            ((Number) b.get("seq")).intValue(), ((Number) a.get("seq")).intValue()))
                    .limit(3).toList());
            return out;
        }
    }
}
