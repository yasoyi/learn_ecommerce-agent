package com.demo.logistics.agent.tools;

import com.demo.logistics.agent.Tool;
import com.demo.logistics.agent.ToolRegistry;
import com.demo.logistics.rag.PolicyIndex;
import com.demo.logistics.rag.PolicyService;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** RAG 检索工具：返回命中的政策原文片段与出处。 */
@Component
public class PolicyTools {

    private final PolicyService policyService;
    private final ToolRegistry registry;

    public PolicyTools(PolicyService policyService, ToolRegistry registry) {
        this.policyService = policyService;
        this.registry = registry;
    }

    @PostConstruct
    public void register() {
        registry.register(new Tool("search_policy",
                "在物流政策知识库中检索与问题相关的条款（RAG）。涉及清关、带电、禁运、时效、理赔、包装、线路覆盖时必须先检索。",
                Tool.schema(Tool.props("query", Tool.param("string", "检索问题")), List.of("query")),
                this::search));
    }

    private Object search(Map<String, Object> args) {
        String query = String.valueOf(args.getOrDefault("query", ""));
        List<PolicyIndex.Hit> hits = policyService.search(query);
        List<Map<String, Object>> items = new ArrayList<>();
        for (PolicyIndex.Hit h : hits) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("doc_key", h.docKey());
            m.put("title", h.title());
            m.put("version", h.version());
            m.put("score", Math.round(h.score() * 100) / 100.0);
            m.put("coverage", Math.round(h.coverage() * 100) / 100.0);
            m.put("excerpt", bestLines(h.chunk(), query, 3));
            m.put("chunk", h.chunk());
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", query);
        out.put("hit_count", items.size());
        out.put("hits", items);
        return out;
    }

    /** 从片段里挑出与问题最相关的几行，避免整段塞给用户。 */
    static String bestLines(String chunk, String query, int maxLines) {
        Set<String> q = new LinkedHashSet<>(PolicyIndex.tokenize(query));
        List<String> lines = new ArrayList<>();
        for (String raw : chunk.split("\n")) {
            String line = raw.trim();
            if (line.length() < 4) continue;
            lines.add(line);
        }
        List<Map.Entry<String, Integer>> scored = new ArrayList<>();
        for (String line : lines) {
            Set<String> overlap = new LinkedHashSet<>(PolicyIndex.tokenize(line));
            overlap.retainAll(q);
            scored.add(Map.entry(line, overlap.size()));
        }
        scored.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        StringBuilder sb = new StringBuilder();
        int taken = 0;
        for (Map.Entry<String, Integer> e : scored) {
            if (taken >= maxLines || e.getValue() <= 0) break;
            if (e.getKey().startsWith("#")) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(e.getKey());
            taken++;
        }
        if (sb.length() == 0) sb.append(chunk.length() > 200 ? chunk.substring(0, 200) : chunk);
        return sb.toString();
    }
}
