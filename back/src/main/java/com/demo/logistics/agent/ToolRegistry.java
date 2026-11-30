package com.demo.logistics.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 工具注册表：既用于规则 Planner 直接调度，也用于导出 OpenAI 风格的工具声明。 */
@Component
public class ToolRegistry {

    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);

    private final Map<String, Tool> tools = new LinkedHashMap<>();

    public void register(Tool tool) {
        tools.put(tool.name(), tool);
    }

    public Tool get(String name) { return tools.get(name); }

    public List<Tool> all() { return new ArrayList<>(tools.values()); }

    public ToolResult invoke(Action action) {
        Tool tool = tools.get(action.tool());
        if (tool == null) {
            return ToolResult.failure(action.tool(), action.args(), "未注册的工具：" + action.tool(), 0);
        }
        long t0 = System.currentTimeMillis();
        try {
            Object data = tool.fn().apply(action.args() == null ? Map.of() : action.args());
            long ms = System.currentTimeMillis() - t0;
            log.info("工具调用 {} {} -> {}ms", action.tool(), action.args(), ms);
            return ToolResult.success(action.tool(), action.args(), data, ms);
        } catch (Exception e) {
            long ms = System.currentTimeMillis() - t0;
            log.warn("工具调用失败 {} {} : {}", action.tool(), action.args(), e.getMessage());
            return ToolResult.failure(action.tool(), action.args(), e.getMessage(), ms);
        }
    }

    /** OpenAI / DeepSeek 兼容的 tools 声明。 */
    public List<Map<String, Object>> schemaList() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Tool t : tools.values()) {
            Map<String, Object> fn = new LinkedHashMap<>();
            fn.put("name", t.name());
            fn.put("description", t.description());
            fn.put("parameters", t.schema());
            out.add(Map.of("type", "function", "function", fn));
        }
        return out;
    }
}
