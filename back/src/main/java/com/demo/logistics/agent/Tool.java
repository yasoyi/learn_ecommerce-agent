package com.demo.logistics.agent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 一个可被 Agent 调用的工具（Function Calling 的单位）。 */
public class Tool {

    private final String name;
    private final String description;
    private final Map<String, Object> schema;
    private final Function<Map<String, Object>, Object> fn;

    public Tool(String name, String description, Map<String, Object> schema,
                Function<Map<String, Object>, Object> fn) {
        this.name = name;
        this.description = description;
        this.schema = schema;
        this.fn = fn;
    }

    public String name() { return name; }
    public String description() { return description; }
    public Map<String, Object> schema() { return schema; }
    public Function<Map<String, Object>, Object> fn() { return fn; }

    // ------------------------------------------------------------- 声明辅助

    public static Map<String, Object> param(String type, String desc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("description", desc);
        return m;
    }

    public static Map<String, Object> props(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    public static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "object");
        m.put("properties", properties);
        m.put("required", required);
        return m;
    }
}
