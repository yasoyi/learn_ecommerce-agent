package com.demo.logistics.agent;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 一次对话的完整结果：回复 + 工具调用链（前端展开可见）。 */
public record ChatResponse(String sessionId, String actor, String intent, String reply,
                           List<Step> steps, long latencyMs, boolean ok, boolean mutated) {

    /** 会写库的工具：前端据此立刻刷新订单/统计。 */
    public static final Set<String> MUTATING_TOOLS =
            Set.of("create_order", "cancel_order", "batch_update_status", "replace_policy", "escalate_to_human");

    public record Step(String tool, Map<String, Object> args, boolean ok, Object data, String error, long ms) {
        public static Step of(ToolResult r) {
            Object data = r.data();
            if (data instanceof List<?> list && list.size() > 5) {
                data = Map.of("count", list.size(), "preview", list.subList(0, 5));
            }
            return new Step(r.name(), r.args(), r.ok(), data, r.error(), r.ms());
        }
    }

    public static boolean anyMutation(List<Step> steps) {
        if (steps == null) return false;
        for (Step s : steps) {
            if (!s.ok() || !MUTATING_TOOLS.contains(s.tool())) continue;
            // create_order 在"缺字段/等合规确认"阶段没有写库，只有 status=created 才算真的改动
            if ("create_order".equals(s.tool()) && s.data() instanceof Map<?, ?> m
                    && !"created".equals(String.valueOf(m.get("status")))) {
                continue;
            }
            return true;
        }
        return false;
    }
}
