package com.demo.logistics.agent;

import java.util.Map;

/** 一次工具调用的执行结果，直接喂给 Planner 的 composer。 */
public record ToolResult(String name, Map<String, Object> args, boolean ok,
                         Object data, String error, long ms) {

    public static ToolResult success(String name, Map<String, Object> args, Object data, long ms) {
        return new ToolResult(name, args, true, data, null, ms);
    }

    public static ToolResult failure(String name, Map<String, Object> args, String error, long ms) {
        return new ToolResult(name, args, false, null, error, ms);
    }
}
