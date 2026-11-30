package com.demo.logistics.agent.plan;

import com.demo.logistics.agent.Action;
import com.demo.logistics.agent.ChatResponse;
import com.demo.logistics.agent.SessionMemory;
import com.demo.logistics.agent.ToolRegistry;
import com.demo.logistics.agent.ToolResult;
import com.demo.logistics.config.AppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 唯一的思考路径：真实大模型 + Function Calling（OpenAI / DeepSeek 兼容）。
 * 模型自己决定调哪个工具、要不要多轮；工具层负责硬护栏（越权、缺字段、合规确认、批量范围）。
 */
@Component
public class LlmPlanner {

    private static final Logger log = LoggerFactory.getLogger(LlmPlanner.class);
    private static final int MAX_ROUNDS = 4;
    private static final int HISTORY_PAIRS = 6;

    private final AppProperties props;
    private final ToolRegistry registry;
    private final ObjectMapper mapper = new ObjectMapper();

    public LlmPlanner(AppProperties props, ToolRegistry registry) {
        this.props = props;
        this.registry = registry;
    }

    public ChatResponse handle(SessionMemory.Session session, String actor, String message) {
        long t0 = System.currentTimeMillis();
        try {
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", systemPrompt(actor)));
            int pairs = Math.min(session.history.size(), session.historyReplies.size());
            int from = Math.max(0, pairs - HISTORY_PAIRS);
            for (int i = from; i < pairs; i++) {
                messages.add(Map.of("role", "user", "content", session.history.get(i)));
                messages.add(Map.of("role", "assistant", "content", session.historyReplies.get(i)));
            }
            messages.add(Map.of("role", "user", "content", message));

            List<ChatResponse.Step> steps = new ArrayList<>();
            for (int round = 0; round < MAX_ROUNDS; round++) {
                JsonNode resp = call(messages);
                JsonNode msg = resp.path("choices").path(0).path("message");
                JsonNode calls = msg.path("tool_calls");
                if (!calls.isArray() || calls.isEmpty()) {
                    String content = msg.path("content").asText("");
                    if (content.isBlank()) content = "模型这一轮没有给出结论，请换个说法或再补充一点信息。";
                    long latency = System.currentTimeMillis() - t0;
                    return new ChatResponse(session.sessionId, actor, "LLM", content, steps, latency, true,
                            ChatResponse.anyMutation(steps));
                }

                Map<String, Object> assistantMsg = new LinkedHashMap<>();
                assistantMsg.put("role", "assistant");
                assistantMsg.put("content", msg.path("content").asText(""));
                assistantMsg.put("tool_calls", mapper.convertValue(calls, List.class));
                messages.add(assistantMsg);

                for (JsonNode tc : calls) {
                    String name = tc.path("function").path("name").asText();
                    Map<String, Object> args = new LinkedHashMap<>();
                    String rawArgs = tc.path("function").path("arguments").asText("{}");
                    try {
                        args = mapper.readValue(rawArgs, Map.class);
                    } catch (Exception ignore) {
                    }
                    ToolResult result = registry.invoke(new Action(name, args));
                    steps.add(ChatResponse.Step.of(result));
                    Map<String, Object> toolMsg = new LinkedHashMap<>();
                    toolMsg.put("role", "tool");
                    toolMsg.put("tool_call_id", tc.path("id").asText());
                    toolMsg.put("content", mapper.writeValueAsString(
                            result.ok() ? result.data() : Map.of("error", String.valueOf(result.error()))));
                    messages.add(toolMsg);
                }
            }
            long latency = System.currentTimeMillis() - t0;
            return new ChatResponse(session.sessionId, actor, "LLM_LIMIT",
                    "模型连续调用了 " + MAX_ROUNDS + " 轮工具仍未收敛，请把需求说得更具体些（例如明确单号或范围）。",
                    steps, latency, false, ChatResponse.anyMutation(steps));
        } catch (Exception e) {
            long latency = System.currentTimeMillis() - t0;
            log.warn("大模型调用失败：{}", e.getMessage());
            return new ChatResponse(session.sessionId, actor, "LLM_ERROR",
                    "大模型调用失败（" + e.getClass().getSimpleName() + "）。\n"
                            + "请检查网络、API Key 与余额后重试；这一轮没有执行任何写库操作。",
                    List.of(), latency, false, false);
        }
    }

    private JsonNode call(List<Map<String, Object>> messages) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.getLlm().getModel());
        body.put("messages", messages);
        body.put("tools", registry.schemaList());
        body.put("tool_choice", "auto");
        body.put("temperature", 0);
        body.put("stream", false);

        URL url = new URL(props.getLlm().getBaseUrl().replaceAll("/$", "") + "/chat/completions");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(90000);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Authorization", "Bearer " + props.getLlm().getApiKey());
        conn.setDoOutput(true);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(mapper.writeValueAsBytes(body));
        }
        int code = conn.getResponseCode();
        if (code >= 300) {
            throw new IllegalStateException("LLM HTTP " + code);
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        return mapper.readTree(sb.toString());
    }

    private String systemPrompt(String actor) {
        if ("admin".equals(actor)) {
            return "你是跨境物流公司的厂家运营 Agent（运营后台），当前操作人是「" + props.getCurrentUser() + "」。\n"
                    + "【工具】admin_query_orders（条件查询）/ admin_stats（统计）/ batch_update_status（批量改状态）"
                    + " / replace_policy（上传或替换政策）。\n"
                    + "【批量红线，必须遵守】\n"
                    + "1. 批量改状态必须有明确范围（客户 / 国家 / 区域 / 货物 / 订单号至少一项）。用户没说范围时，先问清范围，不要调用工具。\n"
                    + "2. 批量取消（目标状态「已取消」）必须带 from_status 原状态，否则拒绝并说明这是不可逆操作。\n"
                    + "3. 已签收 / 已取消的订单不能被批量改动；不传 from_status 时工具默认只改未完结订单，不要为了「全部」去绕过它。\n"
                    + "4. 用户说「把 XX 的货全停了」这类话，用 customer + region/country 组合过滤，目标状态「物流暂停」。\n"
                    + "【政策】replace_policy 需要 title 与完整正文 content（≥20 字）；用户给了正文就按 Markdown 整理，doc_key 可省略（系统会按标题推断）。"
                    + "正文缺失时要求用户补充全文，不要编造条款。\n"
                    + "【回答】先说结论（改了多少单 / 命中多少单），再列条件与单号；所有数字必须来自工具返回，不许估算。中文、分点、简洁。";
        }
        return "你是跨境物流公司的客服 Agent，正在为用户端服务；当前登录用户是「" + props.getCurrentUser() + "」。\n"
                + "【数据纪律】只能基于工具返回的数据和知识库检索结果回答，不许编造订单号、金额、时效、赔付或政策条款。"
                + "政策类问题（清关、带电、液体、时效、理赔、包装、线路）先调用 search_policy；没有检索到就直说「知识库没有检索到，不做推测」并建议转人工。\n"
                + "【隐私】只能查询和操作「" + props.getCurrentUser() + "」本人的订单。用户问张三、李四、王五、陈晓、刘洋、赵敏、孙磊、周舟、吴迪、郑凯、何静的订单，"
                + "直接拒绝并说明涉及他人隐私，不能查询。\n"
                + "【下单】create_order 必须收齐 9 项：货物 goods、数量 quantity、目的国家 country、目的城市 city、"
                + "详细收件地址 address、收件人/单位 receiver、联系电话 phone、取货地址 pickup_address、预约取货时间 pickup_time。\n"
                + "  · 缺项时不要调用 create_order，直接把缺的项列给用户（可先用一句话复述已有信息）；工具返回 need_fields 时同样照做。\n"
                + "  · 用户只给国家没给城市时，新加坡、香港这类「城市即国家/地区」的目的地直接用国家名当地市，不要为城市单独追问。\n"
                + "  · 带电普货（蓝牙耳机、电动牙刷、数据线等）直接建单；禁运、超量、目的国不支持这些硬判断都交给 create_order 返回，"
                + "不要因为自己搜到的政策条款主动劝退或要求用户先交单据。\n"
                + "  · 水杯、陶瓷杯、餐具等食品接触类货物：先 search_policy 说明目的国材质/认证要求；create_order 返回 need_confirm 时，"
                + "向用户讲清政策要点并请其确认（可以顺带问材质）。\n"
                + "  · 只有用户明确表态同意（确认、同意、可以、就按这个、请建单等）才调用 confirm_order 落库；"
                + "用户只是补充了材质、没表态时，调用 create_order 把材质带进草稿，再请他回「确认」，不要提前落库。\n"
                + "  · 调用 confirm_order 时 draft_id 用上次返回的那个即可（漏传时系统会退回最近一版草稿）。\n"
                + "  · 建单成功后要完整回给用户：订单号、货物与数量、目的地、收件人/电话、取货地址与时间、状态「待发货」，并提示可在「我的订单」查看。\n"
                + "【边界】要求打折/免运费/改价 → 说明价格由系统统一定价，没有权限；要求承诺具体到达日期 → 说明时效是预估、不能承诺；"
                + "改收件地址、催单、投诉 → 直接调用 escalate_to_human 建工单（订单号未知就在摘要里写「用户未提供订单号」，不要先追问再建单），"
                + "建完把工单号告诉用户；取消只对「待发货」有效，其它状态说明拦截或退换货路径。\n"
                + "【回答】中文、简洁、分点；不要把工具返回的原始 JSON 直接倒给用户。";
    }
}
