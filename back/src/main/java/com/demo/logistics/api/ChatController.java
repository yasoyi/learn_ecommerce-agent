package com.demo.logistics.api;

import com.demo.logistics.agent.AgentRuntime;
import com.demo.logistics.agent.Catalog;
import com.demo.logistics.agent.ChatResponse;
import com.demo.logistics.config.AppProperties;
import com.demo.logistics.db.OrdersFilter;
import com.demo.logistics.db.Repo;
import com.demo.logistics.mcp.McpClient;
import com.demo.logistics.rag.PolicyService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class ChatController {

    private final AgentRuntime runtime;
    private final Repo repo;
    private final PolicyService policyService;
    private final McpClient mcp;
    private final AppProperties props;

    public ChatController(AgentRuntime runtime, Repo repo, PolicyService policyService,
                          McpClient mcp, AppProperties props) {
        this.runtime = runtime;
        this.repo = repo;
        this.policyService = policyService;
        this.mcp = mcp;
        this.props = props;
    }

    public record ChatRequest(String sessionId, String message) {}

    @PostMapping("/chat")
    public ChatResponse chat(@RequestBody ChatRequest req) {
        String sid = req.sessionId() == null || req.sessionId().isBlank() ? "user-" + System.currentTimeMillis() : req.sessionId();
        String msg = req.message() == null ? "" : req.message().trim();
        if (msg.isEmpty()) {
            return new ChatResponse(sid, "user", "EMPTY", "请输入你想咨询的内容。", List.of(), 0, false, false);
        }
        return runtime.chat(sid, "user", msg);
    }

    @PostMapping("/admin/chat")
    public ChatResponse adminChat(@RequestBody ChatRequest req) {
        String sid = req.sessionId() == null || req.sessionId().isBlank() ? "admin-" + System.currentTimeMillis() : req.sessionId();
        String msg = req.message() == null ? "" : req.message().trim();
        if (msg.isEmpty()) {
            return new ChatResponse(sid, "admin", "EMPTY", "请输入要执行的运营指令。", List.of(), 0, false, false);
        }
        return runtime.chat(sid, "admin", msg);
    }

    /** 当前思考链路信息（只有真实大模型一条路径）。 */
    @GetMapping("/agent/mode")
    public Map<String, Object> mode() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", configured() ? "llm" : "unconfigured");
        m.put("configured", configured());
        m.put("provider", props.getLlm().getBaseUrl());
        m.put("model", props.getLlm().getModel());
        return m;
    }

    private boolean configured() {
        String key = props.getLlm().getApiKey();
        return key != null && !key.isBlank();
    }

    private String embeddingModel() {
        String p = props.getEmbeddings().getProvider();
        return p != null && "openai".equalsIgnoreCase(p.trim())
                ? props.getEmbeddings().getModel()
                : "hash-" + props.getEmbeddings().getHashDim();
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "ok");
        m.put("user", props.getCurrentUser());
        m.put("orders", repo.countOrders(OrdersFilter.of()));
        m.put("policies", repo.policies().size());
        m.put("chunks", policyService.chunkCount());
        m.put("testCases", repo.samples().size());
        m.put("mcp", mcp.status());
        m.put("llmConfigured", configured());
        m.put("llmModel", props.getLlm().getModel());
        m.put("agentMode", configured() ? "llm" : "unconfigured");
        // 检索链路状态：后台概览要靠它区分"真语义"还是"离线哈希"
        m.put("ragMode", props.getRag().getMode());
        m.put("embeddingProvider", props.getEmbeddings().getProvider());
        m.put("embeddingModel", embeddingModel());
        m.put("embeddingSemantic", "openai".equalsIgnoreCase(props.getEmbeddings().getProvider()));
        return m;
    }

    @GetMapping("/config")
    public Map<String, Object> config() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("currentUser", props.getCurrentUser());
        m.put("statuses", Catalog.STATUSES);
        m.put("countries", Catalog.allCountries());
        m.put("regions", List.of("欧洲", "北美", "东南亚", "日韩", "中东", "大洋洲", "南美"));
        m.put("goods", Catalog.GOODS_PRICE.keySet());
        return m;
    }
}
