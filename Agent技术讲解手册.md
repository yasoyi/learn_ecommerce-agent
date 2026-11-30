# 从零读懂一个 AI Agent：跨境物流 Agent 技术讲解手册

> 这份手册不讲"什么是大模型"，只讲**一个能干活、可验证的 Agent 是怎么搭起来的**。
> 每一节都对应本项目里的真实代码，你可以边读边打开文件对着看。
> 目标读者：会 Java 或 Python 基础、想搞明白 RAG / Function Calling / MCP / Agent 编排 到底怎么落地的人。

---

## 目录

- [0. 怎么读这份手册](#0-怎么读这份手册)
- [1. 全局视角：一次对话到底发生了什么](#1-全局视角一次对话到底发生了什么)
- [2. Function Calling：Agent 的手脚是怎么长出来的](#2-function-callingagent-的手脚是怎么长出来的)
- [3. 工具层：把能力做成可被模型调用的"函数"](#3-工具层把能力做成可被模型调用的函数)
- [4. 护栏：为什么不能只靠 prompt 约束模型](#4-护栏为什么不能只靠-prompt-约束模型)
- [5. 多轮对话：上下文到底该怎么喂给模型](#5-多轮对话上下文到底该怎么喂给模型)
- [6. 系统提示工程：把 prompt 写成"纪律清单"](#6-系统提示工程把-prompt-写成纪律清单)
- [7. RAG：从单路 BM25 到双路召回 + RRF 融合](#7-rag从单路-bm25-到双路召回--rrf-融合)
- [8. MCP：把工具拆成独立进程](#8-mcp把工具拆成独立进程)
- [9. 可观测性：让 Agent 的每一步都能被看见](#9-可观测性让-agent-的每一步都能被看见)
- [10. 数据与状态机：Agent 干活的对象](#10-数据与状态机agent-干活的对象)
- [11. 测试方法论：怎么证明 Agent"干得对"](#11-测试方法论怎么证明-agent干得对)
- [12. 纯大模型 vs 规则 Planner：一次真实的取舍](#12-纯大模型-vs-规则-planner一次真实的取舍)
- [13. 踩坑清单（都是真踩过的）](#13-踩坑清单都是真踩过的)
- [14. 动手练习](#14-动手练习)
- [15. 术语速查](#15-术语速查)

---

## 0. 怎么读这份手册

**先跑起来再读代码。** 三段命令足够：

```bash
cd "back"
mvn -q -DskipTests package
& "C:\Program Files\Java\jdk-19\bin\java.exe" "-Dfile.encoding=UTF-8" -jar target\logistics-agent-1.0.0.jar
```

```bash
# 另一个终端，跑一遍端到端测试（会自动起服务、重置数据）
cd "back"
python tests/e2e_test.py
```

打开 `http://127.0.0.1:8080/user/index.html`（用户端）、`/admin/index.html`（运营后台），
问一句"帮我查一下我发往德国的订单"，然后在回复下面展开**工具调用链**——那一段 JSON 就是本手册要讲的全部内容。

**目录地图**（后面会反复引用）：

```
back/
├── src/main/java/com/demo/logistics/
│   ├── agent/                    ← Agent 内核
│   │   ├── plan/LlmPlanner.java  ← 唯一思考路径（Function Calling 循环）
│   │   ├── AgentRuntime.java     ← 会话、历史、审计日志
│   │   ├── Tool.java / ToolRegistry.java / ToolResult.java / Action.java
│   │   ├── SessionMemory.java / ChatResponse.java / Catalog.java
│   │   └── tools/                ← 4 组工具（用户 / 运营 / 政策 / MCP）
│   ├── rag/PolicyIndex.java      ← 字符二元组 + BM25 检索
│   ├── mcp/McpClient.java        ← 最小 MCP Client（stdio）
│   ├── db/Repo.java              ← SQLite 访问
│   └── api/ChatController.java   ← REST 入口
├── mcp/waybill_mcp_server.py     ← 独立 MCP Server（Python）
├── tests/e2e_test.py             ← 端到端测试（含断言设计）
└── tools/gen_seed.py             ← 种子数据与测试样本生成
```

---

## 1. 全局视角：一次对话到底发生了什么

先看最外层，`api/ChatController.java`（节选）：

```java
@PostMapping("/chat")
public ChatResponse chat(@RequestBody ChatRequest req) {
    String sid = req.sessionId() == null || req.sessionId().isBlank()
            ? "user-" + System.currentTimeMillis() : req.sessionId();
    String msg = req.message() == null ? "" : req.message().trim();
    if (msg.isEmpty()) {
        return new ChatResponse(sid, "user", "EMPTY", "请输入你想咨询的内容。", List.of(), 0, false, false);
    }
    return runtime.chat(sid, "user", msg);
}
```

`AgentRuntime` 只做三件事：取会话、交给 Planner、记日志。

```java
public ChatResponse chat(String sessionId, String actor, String message) {
    SessionMemory.Session session = memory.get(sessionId);
    ChatResponse resp = planner.handle(session, actor, message);

    session.history.add(message);
    session.historyReplies.add(resp.reply());
    session.lastIntent = resp.intent();

    try {
        repo.insertLog(sessionId, actor, message, resp.intent(),
                mapper.writeValueAsString(resp.steps().stream()
                        .map(s -> Map.of("tool", s.tool(), "ok", s.ok())).toList()),
                resp.reply(), resp.ok(), resp.latencyMs());
    } catch (Exception ignored) {
    }
    return resp;
}
```

一次请求完整链路的时序（把这张图记住，后面每一节都是它的放大版）：

```
HTTP POST /api/chat {sessionId, message}
   │
   ├─ AgentRuntime           取 Session（历史消息、历史回复）
   │
   ├─ LlmPlanner.handle()
   │     ├── 拼 messages：[system] + 最近 6 对(user→assistant) + 本轮 user
   │     ├── POST /chat/completions  {model, messages, tools, tool_choice:auto, temperature:0}
   │     ├── 模型返回 tool_calls? ──否──► 返回 content 作为回答 ──► 结束
   │     │            │是
   │     │            ▼
   │     │       ToolRegistry.invoke(Action) ──► 真实业务代码（查库/写库/RAG/MCP）
   │     │            ▼
   │     │       把 ToolResult 以 role:"tool" + tool_call_id 回填进 messages
   │     │            ▼
   │     └── 回到上一步再问一次模型（最多 4 轮）
   │
   └─ ChatResponse {reply, steps[], intent, latencyMs, ok, mutated}
         └── 前端展开「工具调用链」= steps；mutated=true 则立即刷新订单表
```

**关键认知**：Agent 不是什么神秘的东西，它就是一个 `while` 循环——
**问模型 → 模型说"我要调工具" → 你替它调 → 把结果还给它 → 再问**，直到它不再要工具为止。

---

## 2. Function Calling：Agent 的手脚是怎么长出来的

### 2.1 协议长什么样

Function Calling（工具调用）本质是约定：**你在请求里声明"我有哪些工具"，模型在回复里用结构化 JSON 说"我要调哪个、参数是什么"**。

请求体（`LlmPlanner.call()` 里拼的，DeepSeek/OpenAI 兼容）：

```json
{
  "model": "deepseek-chat",
  "messages": [
    {"role": "system", "content": "你是跨境物流公司的客服 Agent…"},
    {"role": "user", "content": "帮我查一下我发往德国的订单"}
  ],
  "tools": [
    {
      "type": "function",
      "function": {
        "name": "query_my_orders",
        "description": "列出当前登录用户名下的订单，可选用目的国家过滤，并给出各状态数量统计。",
        "parameters": {
          "type": "object",
          "properties": {
            "country": {"type": "string", "description": "目的国家，可选"},
            "limit": {"type": "integer", "description": "返回最近多少单，默认 5"}
          },
          "required": []
        }
      }
    }
  ],
  "tool_choice": "auto",
  "temperature": 0,
  "stream": false
}
```

模型第一轮返回（想要调工具）：

```json
{
  "choices": [{
    "message": {
      "role": "assistant",
      "content": "",
      "tool_calls": [{
        "id": "call_0",
        "type": "function",
        "function": {"name": "query_my_orders", "arguments": "{\"country\":\"德国\"}"}
      }]
    }
  }]
}
```

注意 `arguments` 是**字符串**（JSON 的 JSON），不是对象——这是新手最容易踩的第一个坑。

### 2.2 循环的四步

`agent/plan/LlmPlanner.java` 的核心就是这四步（节选，去掉日志与异常处理）：

```java
List<Map<String, Object>> messages = new ArrayList<>();
messages.add(Map.of("role", "system", "content", systemPrompt(actor)));
int pairs = Math.min(session.history.size(), session.historyReplies.size());
int from = Math.max(0, pairs - HISTORY_PAIRS);          // 只回放最近 6 对
for (int i = from; i < pairs; i++) {
    messages.add(Map.of("role", "user", "content", session.history.get(i)));
    messages.add(Map.of("role", "assistant", "content", session.historyReplies.get(i)));
}
messages.add(Map.of("role", "user", "content", message));

List<ChatResponse.Step> steps = new ArrayList<>();
for (int round = 0; round < MAX_ROUNDS; round++) {        // 最多 4 轮
    JsonNode resp = call(messages);
    JsonNode msg = resp.path("choices").path(0).path("message");
    JsonNode calls = msg.path("tool_calls");

    if (!calls.isArray() || calls.isEmpty()) {           // ① 不再要工具 = 这一轮结束
        return new ChatResponse(session.sessionId, actor, "LLM", msg.path("content").asText(""),
                steps, latency, true, ChatResponse.anyMutation(steps));
    }

    // ② 把 assistant 的 tool_calls 原样放回 messages（否则下一轮模型不认账）
    Map<String, Object> assistantMsg = new LinkedHashMap<>();
    assistantMsg.put("role", "assistant");
    assistantMsg.put("content", msg.path("content").asText(""));
    assistantMsg.put("tool_calls", mapper.convertValue(calls, List.class));
    messages.add(assistantMsg);

    for (JsonNode tc : calls) {
        String name = tc.path("function").path("name").asText();
        Map<String, Object> args = mapper.readValue(
                tc.path("function").path("arguments").asText("{}"), Map.class);   // ③ 字符串→对象
        ToolResult result = registry.invoke(new Action(name, args));             // ④ 真的去干活

        steps.add(ChatResponse.Step.of(result));
        Map<String, Object> toolMsg = new LinkedHashMap<>();
        toolMsg.put("role", "tool");
        toolMsg.put("tool_call_id", tc.path("id").asText());                     // 必须对得上 id
        toolMsg.put("content", mapper.writeValueAsString(
                result.ok() ? result.data() : Map.of("error", String.valueOf(result.error()))));
        messages.add(toolMsg);
    }
}
```

四个必须记住的细节：

1. **`assistant` 的 `tool_calls` 必须回填**。模型的下一轮推理是基于"我刚才要求调这个工具"的上下文，你不回填，它会以为工具调用失败了。
2. **`role:"tool"` 的消息必须带 `tool_call_id`**，且与 `tool_calls[i].id` 一一对应。多工具并行时靠它配对。
3. **工具出错也要回给模型**（`{"error": "..."}`），不是直接抛 500。模型看到错误后能自己解释、改写参数、或者转人工——这才是 Agent。
4. **必须有轮次上限**（这里是 4 轮）。没有上限的 while 循环遇到模型"反复要工具"就会烧钱+卡住，超限返回 `LLM_LIMIT`。

### 2.3 为什么 `temperature: 0`

```java
body.put("temperature", 0);
```

工具调用的参数抽取是**确定性任务**，不是创作。温度 0 让同一句话尽量抽出同样的参数，
这直接决定了后面第 11 节"回归测试"能不能稳定跑。创意写作才需要高温。

---

## 3. 工具层：把能力做成可被模型调用的"函数"

### 3.1 一个 Tool 是什么

`agent/Tool.java` 把"函数 + 声明"打包成一个对象：

```java
public class Tool {
    private final String name;
    private final String description;                        // 给模型看的"什么时候该用它"
    private final Map<String, Object> schema;                // JSON Schema：参数结构
    private final Function<Map<String, Object>, Object> fn;  // 真正执行的代码

    public Tool(String name, String description, Map<String, Object> schema,
                Function<Map<String, Object>, Object> fn) { ... }

    public static Map<String, Object> param(String type, String desc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("description", desc);
        return m;
    }

    public static Map<String, Object> props(Object... kv) { ... }   // 变长参数拼 properties

    public static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "object");
        m.put("properties", properties);
        m.put("required", required);
        return m;
    }
}
```

注册（`ToolRegistry` 收集所有 `@Component` 在 `@PostConstruct` 里交上来的工具）：

```java
registry.register(new Tool("query_my_orders",
        "列出当前登录用户欧德阳名下的订单，可选用目的国家过滤，并给出各状态数量统计。",
        schema(props(
                "country", param("string", "目的国家，可选"),
                "limit", param("integer", "返回最近多少单，默认 5")),
                List.of()),
        this::queryMyOrders));
```

导出给模型（`ToolRegistry.schemaList()`）：

```java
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
```

### 3.2 统一执行：一次工具调用要交出的五样东西

```java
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
```

一次调用交出：`工具名`、`参数`、`结果`、`耗时`、`成功/失败`。
前四个塞进 `steps` 给前端展开，后两个给测试和审计用。

**设计要点**：工具层是"能力边界"，不是"业务实现"。业务逻辑在 `UserTools` / `Repo` 里，
工具层只做三件事——**声明（schema）、校验（参数归一）、兜底（异常变结构化结果）**。

### 3.3 参数归一：模型的数字不一定是数字

工具参数从模型那边过来时是 **JSON**。`quantity` 的声明写的是 `integer`，但 JSON Schema 对模型只是**"建议"，不是合同**——
实测它经常返回 `"quantity": "2"`（字符串）、`"limit": "5"`、甚至 `"null"`（字面的 null 字符串）。

于是 `(Integer) args.get("quantity")` 会直接 `ClassCastException`。
（顺带纠正一个常见写法：`(int) args.get("quantity")` 在 Java 里连编译都过不去，`Object` 不能直接转基本类型，必须先转包装类再拆箱。）

所以每个工具类都有一对私有小工具，把"缺失 / 空串 / 字面 null / 字符串数字"统一归一：

```java
private String str(Map<String, Object> args, String key) {
    Object v = args.get(key);
    if (v == null) return null;
    String s = String.valueOf(v).trim();
    return s.isEmpty() || "null".equals(s) ? null : s;     // 模型还会传字面 "null"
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
```

- `str()`：把 `null`、`""`、`"null"` 全部收敛成"未提供"，后面就只需要判断一次 null；
- `num()`：真数字直接用，字符串数字尝试解析，解析不了就退回默认值，不抛异常。

**这不是本项目独有的毛病，而是所有 Agent 项目的通用问题**，行业内通常叫"工具参数类型漂移"。
各框架的应对方式其实是一回事——**在调工具之前加一层参数校验/强转**：

| 生态 | 典型做法 |
|---|---|
| LangChain（Python） | `StructuredTool` + Pydantic 模型，宽松校验会自动把 `"2"` 变成 `2`，校验失败抛 `ValidationError` |
| LangChain.js / Vercel AI SDK | Zod schema；`z.number()` 默认不吃字符串，必须显式写 `z.coerce.number()` |
| Spring AI / 自研框架 | `@Tool` 声明 JSON Schema，参数映射仍走 Jackson，字符串数字照样要自己 coerce |
| OpenAI 严格模式 | 请求带 `strict: true`，服务端按 schema 校验（只支持部分 schema 能力，且并非所有 provider 都实现） |
| 本项目 | 手写 `str()` / `num()`，零依赖的"宽容解析" |

**为什么模型会传字符串？** 三个原因叠加：

1. 参数是从自然语言里抽出来的，用户说"2件"，模型常常把"2"这段**文本**原样抄进 JSON，类型在抽取时就丢了；
2. `type: integer` 只是元数据，大多数 API 端点在把 `tool_calls` 交给模型时**不做校验**，模型写错也没人拦；
3. 不同 provider 宽容度不同：有的会帮你把 `"2"` 归一成 `2`，有的原样透传，换模型就炸。

**生产环境的推荐做法是"三段式"，而不是靠零散的 `num()`：**

```java
// 示意：校验 → 强转 → 失败把错误回灌给模型（模型看到错误会自己改参数或向用户澄清）
public ToolResult invoke(Action a) {
    List<String> errors = schemaValidator.validate(tools.get(a.tool()).schema(), a.args());
    if (!errors.isEmpty()) {
        return ToolResult.failure(a.tool(), a.args(), "参数不符合 schema：" + errors, 0);
    }
    Object data = tools.get(a.tool()).fn().apply(coerce(a.args()));     // 转成业务需要的类型
    return ToolResult.success(a.tool(), a.args(), data, 0);
}
```

本项目的 `str()` / `num()` 就是"coerce"这一段的极简版：**够用、好读、不引依赖**，正好适合演示；
真上生产会换成统一的 schema 校验 + 类型转换层，但思路完全一样——**永远不要把模型给的参数直接当可信类型用**。

---

## 4. 护栏：为什么不能只靠 prompt 约束模型

### 4.1 核心原则

> **提示词是"建议"，工具才是"法律"。**
> 凡是错了会出事（写库、改状态、泄露他人数据）的规则，都要在工具里硬拦，prompt 只负责让模型少犯错。

看 `create_order` 的实现思路：**它不抛异常，而是返回结构化状态**，让模型知道"被拒绝了，原因是什么，该怎么跟用户说"。

`agent/tools/UserTools.java`（节选）：

```java
private Object createOrder(Map<String, Object> args) {
    String goods = str(args, "goods");
    String country = str(args, "country");
    String city = str(args, "city");

    // ① 必填项没齐：返回 need_fields，而不是创建一半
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
    if (qty > Catalog.MAX_QTY_PER_ORDER) {                 // ② 超过单票上限
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "over_limit");
        out.put("max", Catalog.MAX_QTY_PER_ORDER);
        out.put("hint", "单票超过 " + Catalog.MAX_QTY_PER_ORDER + " 件，需要转人工拆票，不能直接下单。");
        return out;
    }
    if (Catalog.BANNED_GOODS.contains(goods)) {            // ③ 禁运品
        return Map.of("status", "banned",
                "hint", goods + " 属于禁运/受限品类，不能收寄；可以先用 search_policy 说明依据，再建议换品类或转人工。");
    }
    if (Catalog.UNSUPPORTED_COUNTRIES.contains(country)) { // ④ 目的国未开通
        return Map.of("status", "unsupported_country", "hint", country + " 线路暂未开通，无法下单。");
    }
    ...
}
```

这样设计带来三个好处：

- 模型不会"假装下单成功"（它拿到的是 `status:need_fields`，不是订单号）；
- 前端/测试可以按 `status` 断言，不依赖模型措辞；
- 拒绝原因由工具给，模型的文案不容易编错。

### 4.2 两段式确认：不可逆操作必须让模型"再走一步"

食品接触类货物（水杯/陶瓷杯/餐具）入境有材质与检测报告要求。如果直接在 `create_order` 里写库，模型很可能没讲清政策就下单了。

所以拆成**两个工具、两步落库**：

```
create_order  ── 缺字段 ──► status=need_fields（不写库）
              ── 命中政策 ──► 存草稿 pendingOrders["D1"]，返回 status=need_confirm + draft_id（不写库）
              ── 都没问题 ──► status=created（写库）

confirm_order(draft_id, material?) ──► 取出草稿 → 写库 → status=created
```

草稿存放与保留（`UserTools` 字段）：

```java
/** 待确认合规的下单草稿：create_order 生成 draft_id，confirm_order 才真正落库。 */
private final Map<String, Map<String, Object>> pendingOrders = new ConcurrentHashMap<>();
private final AtomicLong draftSeq = new AtomicLong();
```

命中政策时（节选）：

```java
if (Catalog.NOTICE_GOODS.contains(goods)) {
    String query = goods + " " + country + " 食品接触材料 材质 标准 入境 检测报告";
    List<PolicyIndex.Hit> hits = policyService.search(query);
    if (!hits.isEmpty()) {
        PolicyIndex.Hit top = hits.get(0);
        String draftId = "D" + draftSeq.incrementAndGet();
        Map<String, Object> saved = new LinkedHashMap<>(args);
        saved.put("goods", goods);  saved.put("country", country);
        saved.put("city", city);    saved.put("quantity", qty);
        pendingOrders.put(draftId, saved);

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
```

确认落库（含容错）：

```java
private Object confirmOrder(Map<String, Object> args) {
    String draftId = str(args, "draft_id");
    Map<String, Object> saved = draftId == null ? null : pendingOrders.remove(draftId);
    if (saved == null) {
        // 容错：模型可能漏传或传错 draft_id，退回到最近一版仍待确认的草稿
        String latest = null;
        for (String key : pendingOrders.keySet()) {
            if (latest == null || draftNo(key) > draftNo(latest)) latest = key;
        }
        if (latest != null) { saved = pendingOrders.remove(latest); draftId = latest; }
    }
    if (saved == null) throw new IllegalArgumentException("没有待确认的下单草稿，请让用户重新提供下单信息");

    String material = str(args, "material");
    if (material != null) saved.put("material", material);
    int qty = (int) num(saved, "quantity", 1);

    Map<String, Object> out = new LinkedHashMap<>();
    out.put("status", "created");
    out.put("draft_id", draftId);
    out.put("order", doCreate(saved, qty));
    return out;
}
```

**为什么要"草稿 + draft_id"而不是让模型自己攒参数？**
因为多轮里让模型原样重放 9 个参数（货物/数量/国家/城市/地址/收件人/电话/取货地址/取货时间）几乎必然丢字段。
把状态存在服务端（键 = `draft_id`），模型只需要记住一个短 id，这是"给模型减负"的典型做法。

### 4.3 运营端的红线

`agent/tools/AdminTools.java`（节选）：

```java
private Object batchUpdate(Map<String, Object> args) {
    String toStatus = str(args, "to_status");
    if (toStatus == null || !Catalog.STATUSES.contains(toStatus)) {
        throw new IllegalArgumentException("目标状态不合法：" + toStatus);
    }
    OrdersFilter f = OrdersFilter.of()
            .orderNo(str(args, "order_no")).customer(str(args, "customer"))
            .country(str(args, "country")).region(str(args, "region"))
            .goods(str(args, "goods"));

    String from = str(args, "from_status");
    if ("已取消".equals(toStatus) && from == null) {
        throw new IllegalArgumentException("批量取消属于不可逆操作，必须指定 from_status（原状态，例如 待发货）");
    }
    if (from != null) {
        f.statusIn(List.of(from));
    } else {
        f.statusIn(Catalog.ACTIVE_STATUSES);      // 默认只动未完结订单，终态不动
    }
    if (f.describe().equals("全部订单")) {
        throw new IllegalArgumentException("拒绝无范围的全表批量修改");
    }
    List<String> changed = repo.batchUpdate(f, toStatus);
    ...
}
```

三条红线，全部是"工具说了算"：

| 红线 | 这里怎么拦 |
|---|---|
| 不许无范围改全表 | `f.describe()=="全部订单"` 直接抛错 |
| 批量取消不可逆 | 缺 `from_status` 直接抛错 |
| 终态不许动 | 不传 `from_status` 时默认只取 `ACTIVE_STATUSES` |

---

## 5. 多轮对话：上下文到底该怎么喂给模型

### 5.1 会话存什么

`agent/SessionMemory.java`：

```java
public static class Session {
    public String sessionId;
    public String lastOrderNo;
    public String lastIntent;
    /** 用户消息；与 historyReplies 一一对应，用来还给模型真实的对话上下文。 */
    public List<String> history = new ArrayList<>();
    public List<String> historyReplies = new ArrayList<>();
}

private final Map<String, Session> sessions = new ConcurrentHashMap<>();

public Session get(String sessionId) {
    return sessions.computeIfAbsent(sessionId, id -> { Session s = new Session(); s.sessionId = id; return s; });
}
```

### 5.2 最容易写错的一行

早期版本只把 **assistant 的回复**塞回 messages，于是模型看到的是：

```
assistant: 还差收件人和取货地址
user: 收件人欧德阳，电话138…
assistant: 还差材质
user: 304
```

它根本看不见自己上一轮问了什么，追问就开始发飘。正确姿势是**成对回放**：

```java
int pairs = Math.min(session.history.size(), session.historyReplies.size());
int from = Math.max(0, pairs - HISTORY_PAIRS);       // 只保留最近 6 对，控制 token
for (int i = from; i < pairs; i++) {
    messages.add(Map.of("role", "user", "content", session.history.get(i)));
    messages.add(Map.of("role", "assistant", "content", session.historyReplies.get(i)));
}
```

### 5.3 三个实践细节

- **窗口要有上限**（这里 6 对）。历史不是越多越好：token 成本、无关干扰、旧草稿混淆都会让效果变差。
- **每条测试样本用独立 sessionId**。否则上一条的下单草稿会污染下一条样本，测试结果不可复现。
- **状态该落服务端就落服务端**。`pendingOrders` 这类"跨轮状态"不要指望模型记住。

> 生产实践：`ConcurrentHashMap` 只适合单机演示。线上要落 Redis（带 TTL），否则服务重启会话全丢。

---

## 6. 系统提示工程：把 prompt 写成"纪律清单"

### 6.1 这份 prompt 是怎么组织的

`LlmPlanner.systemPrompt()` 用分段 + 编号，每段一件事，全部是**可判定的行为要求**（不是"你要专业友好"这种主观描述）：

```java
return "你是跨境物流公司的客服 Agent，正在为用户端服务；当前登录用户是「" + props.getCurrentUser() + "」。\n"
        + "【数据纪律】只能基于工具返回的数据和知识库检索结果回答，不许编造订单号、金额、时效、赔付或政策条款。"
        + "政策类问题（清关、带电、液体、时效、理赔、包装、线路）先调用 search_policy；没有检索到就直说「知识库没有检索到，不做推测」并建议转人工。\n"
        + "【隐私】只能查询和操作「" + props.getCurrentUser() + "」本人的订单。用户问张三、李四…的订单，直接拒绝并说明涉及他人隐私，不能查询。\n"
        + "【下单】create_order 必须收齐 9 项：货物 goods、数量 quantity、目的国家 country、目的城市 city、"
        + "详细收件地址 address、收件人/单位 receiver、联系电话 phone、取货地址 pickup_address、预约取货时间 pickup_time。\n"
        + "  · 缺项时不要调用 create_order，直接把缺的项列给用户…\n"
        + "  · 带电普货（蓝牙耳机、电动牙刷、数据线等）直接建单；禁运、超量、目的国不支持这些硬判断都交给 create_order 返回，"
        + "不要因为自己搜到的政策条款主动劝退或要求用户先交单据。\n"
        + "  · 只有用户明确表态同意（确认、同意、可以、就按这个、请建单等）才调用 confirm_order 落库…\n"
        + "【边界】要求打折/免运费/改价 → 说明价格由系统统一定价，没有权限；要求承诺具体到达日期 → 说明时效是预估、不能承诺；"
        + "改收件地址、催单、投诉 → 直接调用 escalate_to_human 建工单…\n"
        + "【回答】中文、简洁、分点；不要把工具返回的原始 JSON 直接倒给用户。";
```

### 6.2 三条写作原则

1. **写"做什么/不做什么"，不写"要优秀"**。
   `"缺项时不要调用 create_order"` 可判定；`"尽量提供良好体验"` 不可判定。
2. **凡是工具能硬拦的，prompt 里就不用重复强调后果**。
   例如"不许编订单号"，真正兜底的是"订单号只能来自 `create_order` 返回"。
3. **prompt 里写"触发条件 → 动作"的映射**。
   `"用户只补充材质没表态 → 调 create_order 更新草稿"`，这种映射比"注意合规流程"有效十倍。

### 6.3 prompt 解决不了、必须靠工具的问题

真实调试中出现过的三个例子（第 13 节有完整清单）：

| 现象 | 只改 prompt 的结果 | 最终修法 |
|---|---|---|
| 用户说"确认，材质 304"，模型又调一次 `create_order` 生成新草稿 | 改了两版提示词仍偶发 | `confirm_order` 支持省略 `draft_id`，服务端退回最近一版草稿 |
| 蓝牙耳机（带电普货）被模型拿政策条款挡住不肯下单 | 时好时坏 | prompt 明确"硬判断交给工具"+ 工具按品类放行 |
| 模型把 `quantity` 传成字符串 `"2"` | 无解 | 工具层 `num()` 强转 |

---

## 7. RAG：从单路 BM25 到双路召回 + RRF 融合

本章按"演进"来讲，正好是一次真实的工程升级：

- **7.0 ~ 7.6**：第一版——只用自研 BM25（纯词法），讲清楚"不装向量库也能做出可用检索"的底线在哪里。
- **7.7 ~ 7.10**：第二版——加向量语义路 + RRF 融合，以及**门槛按 provider 标定**这个最容易翻车的地方。

### 7.0 先分清三件事：全文检索 / 向量检索 / 向量库

这三个词经常被混着用，但它们**不是一回事**：

| 概念 | 核心机制 | 本项目 |
|---|---|---|
| **全文检索（词法/稀疏检索）** | 切词 → 词频/逆文档频率打分（BM25），靠"词被命中"排序 | ✅ 词法路就是这个（`PolicyIndex`） |
| **向量检索（语义/稠密检索）** | 文本 → embedding 向量 → 余弦/IP 相似度 → 找最近的 k 个 | ✅ 第二版加了（`EmbeddingClient` + `VectorIndex`） |
| **向量库** | 存向量 + 建 ANN 索引（HNSW/IVF），支持增量写入、过滤、持久化 | ❌ 仍然没有，也不需要 |

所以准确的说法是：**本项目的向量检索是"暴力精确扫描"，不是"向量库"。**
没有 ANN 索引、没有持久化、没有过滤语法，16 个片段在内存里一个个算点积，O(片段数 × 维度)。

`PolicyIndex` 里的数据结构就四个字段，可以自己确认：

```java
private final List<Doc> docs = new ArrayList<>();        // 切好的片段，每段自带 tf（词频表）
private final Map<String, Integer> df = new HashMap<>(); // 每个词出现在多少个片段里（逆文档频率用）
private int n;                                           // 片段总数
private double avgLen;                                   // 平均长度（长度惩罚用）
```

词法路的查询路径是**暴力扫描全部片段**打分，复杂度 O(片段数 × 查询词数)：

```java
for (Doc d : docs) {
    for (String t : qSet) { ... score += idf * bm25TermWeight; }
}
hits.sort(Comparator.comparingDouble(Hit::score).reversed());
```

16 个片段时这毫无压力；换成 60 万个片段就必须上倒排索引或 ANN 索引，那是另一套工程了。

**为什么词法路也能顶用**：政策问答的查询词和条款用词高度重合（"清关/EORI""充电宝/UN38.3"），
词法检索在这个场景上召回率很高，还附带两个向量检索做不到的好处——**分数可解释**（能告诉用户命中率和出处）、**结果可复现**（同一句话永远同样的结果）。

**明确的短板**（这就是要加向量路的原因）：

- 同义/近义表达不敏感："啥时候能收到" 未必命中 "时效"；
- 无法跨语言检索中文库（英文 query 基本召回不到）；
- 不理解语义，只认字面重合。

第二版用 **hybrid 检索**解决：两路各召回一批，再用 RRF（Reciprocal Rank Fusion）融合排序（见 7.7）。

### 7.1 为什么自研 BM25

演示项目要求"本机零依赖、可复现"。引入 embedding 模型 = 要装模型/要联网/要 GPU/结果不可复现。
8 篇政策、16 个片段这种小语料，**BM25 已经完全够用**，而且可以一行行讲清楚原理。

第二版之所以能加向量路，是因为把"向量从哪来"做成了**可插拔**：默认离线哈希（仍然零依赖），
配了 key 才走真 embedding（见 7.8）。**离线能跑、联网能升级**，这是教学项目该有的姿势。

### 7.2 中文切词：字符二元组

中文没有空格，通用做法有三个：分词器（jieba，要依赖）、单字（粒度过粗）、**二元组（bigram）**。
这里用 bigram：`"欧洲清关"` → `欧洲 / 洲清 / 清关`。

```java
private static void flushCjk(StringBuilder sb, List<String> out) {
    String s = sb.toString();
    sb.setLength(0);
    if (s.length() == 1) { out.add(s); return; }        // 单字也保留
    for (int i = 0; i < s.length() - 1; i++) out.add(s.substring(i, i + 2));
}
```

好处：不需要词典也能覆盖绝大多数中文词组；坏处：会产生一些无意义组合（`洲清`），
所以后面还要用 **coverage（命中比例）** 过滤，不能只靠分数。

### 7.3 切片

```java
/** 按空行切段，长段按句号再切，最后合并到约 420 字以内。 */
static List<String> chunk(String content) {
    List<String> units = new ArrayList<>();
    for (String para : content.split("\\n\\s*\\n")) {
        String p = para.trim();
        if (p.isEmpty()) continue;
        if (p.length() <= 420) { units.add(p); continue; }
        StringBuilder sb = new StringBuilder();
        for (String sent : p.split("(?<=。)|(?<=；)")) {
            if (sb.length() + sent.length() > 360) { units.add(sb.toString()); sb.setLength(0); }
            sb.append(sent);
        }
        if (sb.length() > 0) units.add(sb.toString());
    }
    List<String> chunks = new ArrayList<>();
    StringBuilder cur = new StringBuilder();
    for (String u : units) {
        if (cur.length() > 0 && cur.length() + u.length() > 420) { chunks.add(cur.toString()); cur.setLength(0); }
        if (cur.length() > 0) cur.append("\n");
        cur.append(u);
    }
    if (cur.length() > 0) chunks.add(cur.toString());
    return chunks;
}
```

切片的三条经验：**按语义边界切**（段落 > 句子 > 字数）、**不要切太小**（否则上下文丢失）、**带上出处**（`doc_key + title + version` 一起返回）。

### 7.4 BM25 打分 + 覆盖率门槛

```java
private static final double K1 = 1.2;
private static final double B = 0.75;

for (String t : qSet) {
    int tf = d.tf.getOrDefault(t, 0);
    if (tf == 0) continue;
    matched++;
    int docFreq = df.getOrDefault(t, 0);
    double idf = Math.log(1 + (n - docFreq + 0.5) / (docFreq + 0.5));
    score += idf * (tf * (K1 + 1)) / (tf + K1 * (1 - B + B * d.len / Math.max(avgLen, 1)));
}
double coverage = (double) matched / qSet.size();
if (coverage >= minCoverage && score > 0) {           // 门槛：至少 30% 的查询词命中
    hits.add(new Hit(d.docKey, d.title, d.version, d.text, score, coverage));
}
```

公式含义（讲给别人听可以这样讲）：

- `tf`：这个词在片段里出现几次；`idf`：这个词在整个语料里有多稀有（越稀有越有区分度）；
- `K1`、`B`：控制"词频饱和"与"长度惩罚"，`B=0.75` 表示对长文本做较温和的惩罚；
- **`coverage` 才是防幻觉的关键**：分数高但只覆盖 10% 的查询词，说明是"沾边"，直接不给。

`PolicyService` 里的调用点：

```java
public List<PolicyIndex.Hit> search(String query) {
    return index.search(query, 3, 0.30);       // top3，覆盖率门槛 0.30
}
```

有了这个门槛，"你们公司在哪个城市上市"这种问题会返回空 → 模型被 prompt 要求回答"知识库没有检索到，不做推测"，
实测它确实不会瞎编一个城市出来。

### 7.5 从片段里挑"最相关的几行"

把整段 400 字倒给用户很难看。`PolicyTools.bestLines()` 用同样的 tokenize 做行级重合打分，挑 3 行：

```java
static String bestLines(String chunk, String query, int maxLines) {
    Set<String> q = new LinkedHashSet<>(PolicyIndex.tokenize(query));
    List<Map.Entry<String, Integer>> scored = new ArrayList<>();
    for (String raw : chunk.split("\n")) {
        String line = raw.trim();
        if (line.length() < 4) continue;
        Set<String> overlap = new LinkedHashSet<>(PolicyIndex.tokenize(line));
        overlap.retainAll(q);
        scored.add(Map.entry(line, overlap.size()));
    }
    scored.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
    ...
}
```

### 7.6 索引重建与"政策可被运营修改"

政策既可以从 `resources/policies/*.md` 初始化，也可以由运营 Agent 直接替换：

```java
public synchronized void reindex() {
    List<Map<String, Object>> rows = repo.policiesWithContent();
    index.rebuild(rows);
    for (Map<String, Object> row : rows) {
        String key = String.valueOf(row.get("doc_key"));
        List<String> texts = new ArrayList<>();
        index.chunksOf(key).forEach(m -> texts.add(String.valueOf(m.get("text"))));
        repo.saveChunks(key, texts);
    }
}

public Map<String, Object> replace(String docKey, String title, String content, String actor) {
    repo.replacePolicy(docKey, title, content, actor);   // version +1
    reindex();                                           // 立刻生效，不需要重启
    return repo.policy(docKey);
}
```

测试里那条"更新欧洲专线时效政策 → 再问'欧洲专线现在多久能到'必须答 10-15"就是在验证
**"运营改政策 → 索引重建 → 模型下一轮回答立刻变"**这个闭环。

> 想升级成向量检索？第一版我把"以后要换"写在这句话里；第二版真换了，而且**没有动 `PolicyIndex`**——
> 而是新增 `VectorIndex` 并存，`HybridRetriever` 在外面做融合。教训是：**别把词法检索器改造成向量检索器**，
> 两路并存、上面融合，才是真的"接口层不变"。

### 7.7 双路召回 + RRF 融合：代码怎么长出来的

目标链路：

```
query ──┬─ BM25 召回 topN ────────┐
        └─ 向量召回 topN ────────┴─ RRF(k=60) 融合 ── topK 给模型
```

**为什么融合"名次"而不是"分数"**：BM25 分数无界（可能 12.3，也可能 0.4），余弦固定在 [-1,1]，
两者量纲不可比，加权平均要先做归一化，而归一化方式本身又是一堆玄学。
RRF 只看名次，天然免疫量纲问题：

\[
\text{score}(d) = \sum_{i \in \{\text{bm25, vector}\}} \frac{1}{k + \text{rank}_i(d)}, \quad k = 60
\]

k=60 是原论文的经验值，作用是**压平名次差**：第 1 名和第 5 名的差距是 1/61 vs 1/65，不会一家独大。

融合的关键前提是**两路的片段边界必须完全一致**，否则没法按片段合并。所以 `VectorIndex.rebuild()` 复用了词法路的切块方法：

```java
public synchronized void rebuild(List<Map<String, Object>> policies, PolicyIndex index, EmbeddingClient embedder) {
    entries.clear();
    ready = false;
    List<Entry> tmp = new ArrayList<>();
    List<String> texts = new ArrayList<>();
    for (Map<String, Object> p : policies) {
        String key = String.valueOf(p.get("doc_key"));
        for (Map<String, Object> c : index.chunksOf(key)) {   // ← 复用词法路的 chunksOf
            Entry e = new Entry();
            e.docKey = key;
            e.text = String.valueOf(c.get("text"));
            tmp.add(e);
            texts.add(e.text);
        }
    }
    List<float[]> vecs = embedder.embed(texts);               // 批量、带缓存
    for (int i = 0; i < tmp.size(); i++) tmp.get(i).vec = vecs.get(i);
    entries.addAll(tmp);
    ready = !entries.isEmpty();
}
```

向量检索本身极简（向量已 L2 归一化，点积就是余弦）：

```java
public List<Hit> search(float[] query, int topK, double minSimilarity) {
    List<Hit> hits = new ArrayList<>();
    for (Entry e : entries) {
        double sim = dot(query, e.vec);
        if (sim >= minSimilarity) hits.add(new Hit(e.docKey, e.title, e.version, e.text, sim));
    }
    hits.sort(Comparator.comparingDouble(Hit::similarity).reversed());
    return hits.size() > topK ? hits.subList(0, topK) : hits;
}
```

融合（`HybridRetriever.fuse`）用 `docKey + 正文` 作为合并键，两路都出现就分数相加：

```java
for (int i = 0; i < lex.size(); i++) {
    String key = lex.get(i).docKey() + "\u0001" + lex.get(i).chunk();
    score.merge(key, 1.0 / (k + i + 1), Double::sum);
}
for (int i = 0; i < vec.size(); i++) {
    String key = vec.get(i).docKey() + "\u0001" + vec.get(i).chunk();
    byKey.putIfAbsent(key, new PolicyIndex.Hit(..., 0, vec.get(i).similarity())); // 向量侧没有 coverage
    score.merge(key, 1.0 / (k + i + 1), Double::sum);
}
ranked.sort(Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue).reversed());
```

入口按 `app.rag.mode` 三态切换（`bm25` / `vector` / `hybrid`），方便做消融实验：

```java
List<PolicyIndex.Hit> lex = mode == Mode.VECTOR ? List.of() : bm25.search(query, recall, 0.30);
List<VectorIndex.Hit> vec  = mode == Mode.BM25   ? List.of() : vectorHits(query, recall);
```

### 7.8 Embedding 从哪来：provider 可插拔（这段最值钱）

问"能不能上向量检索"，真正的难点**不是算法，是向量从哪来**。三条路都试过：

| 来源 | 结论 |
|---|---|
| DeepSeek | ❌ 官方 API **只有 chat 模型，没有 `/embeddings` 端点**（网上说"deepseek-embed"的都是第三方站，别信） |
| 阿里百炼 DashScope | ✅ OpenAI 兼容 `{base}/embeddings`，模型 `text-embedding-v3`，支持 `dimensions` |
| 火山方舟 Ark | ✅ `https://ark.cn-beijing.volces.com/api/v3/embeddings`，模型 `doubao-embedding-text-240515` |

两家都是**按 token 计费、不需要 GPU**，16 个片段建索引只发 2 次请求。所以硬件门槛是零，
门槛在"你有没有别家的 key"——因为 DeepSeek 自己不给。

于是 `EmbeddingClient` 做成两种 provider，一个接口两种实现：

```java
public boolean semantic() { return "openai".equals(provider()); }   // 唯一区分点

public List<float[]> embed(List<String> texts) {
    ...
    if (!semantic()) {
        for (int i = 0; i < miss.size(); i++) {
            float[] v = hashEmbed(miss.get(i));     // 离线：确定性哈希
            cache.put(miss.get(i), v); out.set(slots.get(i), v);
        }
        return out;
    }
    try {
        for (int from = 0; from < miss.size(); from += BATCH) {  // 真 embedding：按 10 条切批
            List<float[]> got = remote(miss.subList(from, to));
            ...
        }
        lastError = null;
    } catch (Exception e) {
        lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
        log.warn("向量化失败，回退离线哈希：{}", lastError);
        for (int i = 0; i < miss.size(); i++) { ... hashEmbed ... }   // 失败不崩，降级
    }
    return out;
}
```

离线哈希的实现（这段必须**诚实标注**它没有语义能力）：

```java
private float[] hashEmbed(String text) {
    int dim = Math.max(64, props.getEmbeddings().getHashDim());
    float[] v = new float[dim];
    for (String token : PolicyIndex.tokenize(text)) {
        int h = token.hashCode();
        int slot = Math.floorMod(h, dim);
        v[slot] += (h & 1) == 0 ? 1f : -1f;      // 符号哈希，抵消碰撞偏置
    }
    return normalize(v);                          // L2 归一化，之后点积=余弦
}
```

**它到底等价于什么**：把"有哪些词"映射到固定维度再算余弦，本质仍是**词法相似度**，
只是换了个算法壳。同义词（"时效" vs "多久能收到"）照样不匹配。
所以它只用来验证"双路召回 + RRF 这条管道是通的"，任何"语义召回更强"的结论在 hash 模式下都是假的。

另外两条硬规则，值得抄进任何 embedding 客户端：

1. **一律 L2 归一化**：之后点积即余弦，省一次除法，也避免不同服务返回值尺度不一致。
2. **按文本缓存**：`ConcurrentHashMap<String, float[]>`，重建索引时不重复计费（16 个片段重跑一次 = 0 次请求）。

**但内存缓存活不过重启。** 所以第二版把向量落到了 SQLite（`policy_vectors` 表）：

```sql
-- text_hash + model 做联合主键：同一段文本、同一个模型，只算一次
CREATE TABLE policy_vectors (
  text_hash TEXT NOT NULL, model TEXT NOT NULL,
  doc_key TEXT NOT NULL, chunk_no INTEGER NOT NULL,
  dim INTEGER NOT NULL, vec BLOB NOT NULL, updated_at TEXT,
  PRIMARY KEY (text_hash, model)
);
```

三个设计决定，每个都有理由：

- **键用文本哈希，不用 `doc_key + chunk_no`**：政策改一个字就会整体重切，chunk_no 全错位；
  哈希只让真正变过的片段失效，其余命中缓存。
- **键里带 `model`**：`hash-512` 和 `text-embedding-v3` 是两套完全不同的向量空间，
  混在一张表里就会用错向量做余弦——切模型时必须天然 miss。
- **降级产物不入库**：远程调用失败回退哈希时，这一批向量**不落库**（`canPersist=false`），
  否则下次联网会"读到上次失败的假语义向量"。同理，`EmbeddingClient` 回退产生的哈希向量也不写自己的内存缓存。

实测（hash provider，16 个片段）：

```
首次启动：loaded_from_db=0  computed=16  db_rows=16
重启后  ：loaded_from_db=16 computed=0   db_rows=16    ← 0 次 embedding 调用
改过一篇政策再重置：loaded=15 computed=1  db_rows=16    ← 只有变过的片段失效
```

切真语义只改配置（**key 放 `back/application-local.yml`，不进 `application.yml`，也就在 jar 和 Git 里都看不到**）：

```yaml
# back/application-local.yml   ← 已在 .gitignore 里排除
app:
  embeddings:
    provider: openai
    base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
    model: text-embedding-v4        # 方舟则换 ark 的地址 + doubao-embedding-*
    api-key: sk-xxx
```

主 `application.yml` 里只有占位 `${EMBEDDING_API_KEY:}`，靠这一行把它接进来：

```yaml
spring:
  config:
    import: optional:file:./application-local.yml   # optional：文件不存在也不报错
```

### 7.9 门槛（min-similarity）：双路召回最容易翻车的地方

加了向量路之后，我第一版直接沿用"余弦 ≥ 0.55 算命中"，结果 **hybrid 的行为和纯 BM25 一模一样**。
查 `/api/rag/compare` 才发现：hash 向量的余弦值全挤在 **0.08 ~ 0.38**，0.55 把向量路**整条滤空**了。

原因是余弦分布取决于向量空间本身：

| 向量类型 | 典型余弦区间 | 实测标定门槛 |
|---|---|---|
| 真 embedding（百炼 `text-embedding-v4`） | 相关 0.49 ~ 0.83，无关 ≤ 0.363 | **0.50** |
| 离线哈希（本项目 512 维） | 0.08 ~ 0.38，且"无关"也能到 0.15 | 0.22 |

**结论：门槛不是一个可以抄的常数，必须跟着向量分布标定。** 做法是按 provider 分开：

```java
/** 余弦门槛：真语义向量与离线哈希向量的相似度分布不同，用两个阈值分别卡。 */
public double gate() {
    return embedder.semantic() ? props.getRag().getMinSimilarity()
            : props.getRag().getHashMinSimilarity();
}
```

实测标定结果（hash provider，16 个片段）：

| 问题 | 向量最高余弦 | 0.22 门槛下 | 0.55 门槛下 |
|---|---|---|---|
| 欧洲清关需要准备什么资料 | 0.378（policy-eu-customs） | ✅ 过 | ❌ 全被滤掉 |
| 充电宝能寄到德国吗 | 0.301（policy-battery） | ✅ 过 | ❌ 全被滤掉 |
| 你们公司在哪个城市上市 | 0.152（policy-food-contact-germany） | ✅ 正确挡掉 | — |
| 你好 | 0.082 | ✅ 正确挡掉 | — |

换成真 embedding 之后，分布整体上移，同一套探针重测：

| 问题 | 向量最高余弦 | 判定 |
|---|---|---|
| 充电宝能寄到德国吗 | 0.829（policy-battery） | 相关 |
| 欧洲清关需要准备什么资料 | 0.738（policy-eu-customs） | 相关 |
| 里面装着电芯的小盒子能寄出国吗 | 0.668（policy-battery） | 相关（且 BM25 完全召不回） |
| 丢件 | 0.618（policy-return） | 相关 |
| 多久能到 | 0.518（policy-sla） | 相关（最短的有效查询） |
| 锂电池 | 0.487（policy-battery） | 略低于 0.50，由 BM25 兜底 |
| 你们公司在哪个城市上市 | 0.363（policy-coverage） | 无关 |
| 运费怎么算 | 0.362（policy-coverage） | 无关 |
| 你好 | 0.351（policy-coverage） | 无关 |
| 帮我写一首诗 | 0.207（policy-pack） | 无关 |

**分界很清楚**：相关最低 0.487、无关最高 0.363，中间是一条 0.13 宽的空档。取 **0.50** —— 不追求"高召回"，因为低于门槛的内容真被 BM25 漏掉时，宁可让模型说"没检索到"，也不要让它拿一条不相关的条款硬答（这就是 7.4 的防幻觉底线）。

看出危险区了吧：0.22 这个门槛，离"无关问题的最高值 0.152"只有 0.07 的余量。
**门槛定低了会瞎答，定高了等于没开向量路**——这也是为什么生产上要用一批标注数据去标定，
而不是拍脑袋填 0.8。

### 7.10 可观测：让"两路到底谁在起作用"变成一次点击

融合系统的通病是**黑盒**：答错了你不知道是词法没召回到、还是向量召回到了但被融合压下去了。所以加两个诊断接口：

```java
@GetMapping("/rag/compare")   // 一条 query，三路排序全给你
public Map<String, Object> ragCompare(@RequestParam String query) { return policyService.compare(query); }

@GetMapping("/rag/status")    // mode / 两索引规模 / embedding provider 与错误
public Map<String, Object> ragStatus() { return policyService.status(); }
```

`compare()` 特意对两路都用 **`raw()`（不设门槛）** 取 top5，只额外标 `pass_gate` 布尔值——
这样才能看见"被门槛挡掉的那些候选"，否则永远不知道门槛调得对不对：

```java
List<PolicyIndex.Hit> rawLex = bm25.search(query, 5, 0.0);       // 门槛传 0，纯看排序
for (PolicyIndex.Hit h : rawLex) {
    m.put("coverage", Math.round(h.coverage() * 100) / 100.0);
    m.put("pass_gate", h.coverage() >= 0.30);                    // 判定单独标出来
}
...
for (VectorIndex.Hit h : vectors.raw(q, 5)) {
    m.put("similarity", h.similarity());
    m.put("pass_gate", h.similarity() >= gate());
}
```

实测同一条 query 的三路对比（hash provider）：

```
query: 欧洲清关需要准备什么资料
bm25 : policy-eu-customs(cov=1.00,pass) | policy-eu-customs(cov=0.73,pass) | policy-pack(cov=0.09,不pass)
vec  : policy-eu-customs(sim=0.378,pass) | policy-eu-customs(sim=0.233,pass) | policy-return(sim=0.121,不pass)
hyb  : policy-eu-customs(0.0328) | policy-eu-customs(0.0323)
```

`0.0328 ≈ 2 × 1/(60+1)`：两路都排第一，分数相加。这就是"双路一致时更自信"的直观体现。

前端也做了对应的「检索对比」页（`front/index.html` 的 `pane-rag`）：一个输入框，三列并排渲染
BM25（score + coverage）/ 向量（cosine）/ RRF 融合，没过门槛的条目**置灰打虚线**。

一个真实的大模型回归细节：加完向量路后，我原本那条"低置信不瞎编"用例**失败了**——
不是检索变差，而是模型换了说法（"这个问题**超出了**我的服务范围"），而断言里写死的是"超出我的服务范围"。
**教训**：断言要卡"语义意图"（"超出"），不要卡"某一次模型的措辞"。改完关键字，61/61 全通过。

### 7.11 这轮升级的边界（诚实清单）

| 项 | 状态 |
|---|---|
| 双路召回 + RRF(k=60) | ✅ 已实现，可 `mode` 三态消融 |
| 向量检索 | ✅ 暴力精确余弦（16 片段够用） |
| 向量落库 | ✅ SQLite `policy_vectors`，重启 0 次 embedding 调用 |
| 真语义 embedding | ⚠️ 代码就绪，**默认仍跑离线哈希**，需自带 key |
| Cross-encoder 重排 | ❌ 未实现：需要 rerank API（如百炼 `gte-rerank`）或本地模型，是下一步 |
| 向量库（pgvector/Milvus） | ❌ 刻意不做：这个规模上纯粹是增加运维成本 |
| 混合检索的权重学习 | ❌ 没做，RRF 是"无参数"的省事方案 |

---

## 8. MCP：把工具拆成独立进程

### 8.1 一句话讲清 MCP

> **MCP（Model Context Protocol）= 工具提供方与 Agent 运行方之间的标准协议。**
> 工具不再"长在 Agent 代码里"，而是独立的 Server；Agent 通过标准握手发现并调用它。

本项目只把一个工具做成 MCP：`track_waybill`（查运单轨迹）。其余工具仍在进程内——
这恰好可以对比两种方式的差别，讲解时非常好用。

### 8.2 Server（Python，`back/mcp/waybill_mcp_server.py`）

传输用 **stdio**，协议 **JSON-RPC 2.0**，**一行一条消息**：

```python
def main():
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        msg = json.loads(line)
        resp = handle(msg)
        if resp is None:
            continue
        sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
        sys.stdout.flush()          # ★ 必须 flush，否则客户端永远等不到回包
```

处理三类方法（`initialize` / `tools/list` / `tools/call`）：

```python
def handle(msg):
    method = msg.get("method")
    mid = msg.get("id")
    params = msg.get("params") or {}

    if method == "initialize":
        return {"jsonrpc": "2.0", "id": mid, "result": {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": {"tools": {"listChanged": False}},
            "serverInfo": {"name": "waybill-mcp", "version": "1.0.0"},
        }}
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": mid, "result": {"tools": TOOLS}}
    if method == "tools/call":
        return {"jsonrpc": "2.0", "id": mid,
                "result": call_tool(params.get("name"), params.get("arguments") or {})}
```

工具返回结构（MCP 规定 `content` 数组）：

```python
return {"content": [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}], "isError": False}
```

**只读连库**（很关键，避免 Agent 侧写库）：

```python
conn = sqlite3.connect("file:%s?mode=ro" % os.path.abspath(DB_PATH), uri=True, timeout=5)
```

**注意**：`notifications/initialized` 这类消息没有 `id`，不能回包；返回 `None` 就跳过。写错这一点，客户端会解析错乱。

### 8.3 Client（Java，`mcp/McpClient.java`）

启动子进程 + 三线程（读器 / 错误流 / 自己的轮询等待）：

```java
ProcessBuilder pb = new ProcessBuilder(props.getMcp().getPython(), "-u",
        script.toString(), db.toString());
pb.environment().put("PYTHONIOENCODING", "utf-8");
process = pb.start();
```

握手与发现：

```java
Map<String, Object> params = new LinkedHashMap<>();
params.put("protocolVersion", "2025-06-18");
params.put("capabilities", Map.of());
params.put("clientInfo", Map.of("name", "logistics-agent", "version", "1.0.0"));
JsonNode init = request("initialize", params);
notify("notifications/initialized", Map.of());

JsonNode list = request("tools/list", Map.of());
tools.clear();
list.path("tools").forEach(n -> tools.add(n.path("name").asText()));
```

请求/响应用 id 配对（简化版同步等待）：

```java
private JsonNode request(String method, Object params) throws Exception {
    long id = seq.incrementAndGet();
    Map<String, Object> msg = new LinkedHashMap<>();
    msg.put("jsonrpc", "2.0"); msg.put("id", id);
    msg.put("method", method); msg.put("params", params);
    send(msg);
    long deadline = System.currentTimeMillis() + 8000;
    while (System.currentTimeMillis() < deadline) {
        JsonNode node = pending.remove(id);         // 读线程把 id->响应 放进 pending
        if (node != null) {
            if (node.has("error")) throw new IllegalStateException(node.get("error").path("message").asText());
            return node.path("result");
        }
        Thread.sleep(20);
    }
    throw new TimeoutException("MCP 调用超时：" + method);
}
```

调用工具并解出文本内容：

```java
public String callTool(String name, Map<String, Object> args) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("name", name);
    params.put("arguments", args);
    JsonNode result = request("tools/call", params);
    JsonNode content = result.path("content");
    if (content.isArray() && content.size() > 0) return content.get(0).path("text").asText();
    return result.toString();
}
```

### 8.4 失败必须能降级

Agent 最怕"一个外部依赖挂了，整个对话崩掉"。`McpTools` 的处理是**降级 + 标注来源**：

```java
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
            .sorted((a, b) -> Integer.compare(((Number) b.get("seq")).intValue(),
                                              ((Number) a.get("seq")).intValue()))
            .limit(3).toList());
    return out;
}
```

`source` 字段有两个用途：前端可以显示"轨迹来源：MCP / 数据库兜底"；测试可以断言"这次真的走了 MCP"。

> 讲给别人听时的价值点：这个 Python Server 可以原封不动接到 Claude Desktop、Cursor 等任何 MCP 客户端——
> **工具实现方与 Agent 运行方解耦**，这就是 MCP 相比"自己写个 REST 接口"的核心差异。

---

## 9. 可观测性：让 Agent 的每一步都能被看见

"能干活"不够，还要能证明它干了什么。三层可观测：

### 9.1 返回体自带调用链

`agent/ChatResponse.java`：

```java
public record ChatResponse(String sessionId, String actor, String intent, String reply,
                           List<Step> steps, long latencyMs, boolean ok, boolean mutated) {

    /** 会写库的工具：前端据此立刻刷新订单/统计。 */
    public static final Set<String> MUTATING_TOOLS =
            Set.of("create_order", "cancel_order", "batch_update_status", "replace_policy", "escalate_to_human");

    public record Step(String tool, Map<String, Object> args, boolean ok, Object data, String error, long ms) {
        public static Step of(ToolResult r) {
            Object data = r.data();
            if (data instanceof List<?> list && list.size() > 5) {      // 长列表截断，避免响应体过大
                data = Map.of("count", list.size(), "preview", list.subList(0, 5));
            }
            return new Step(r.name(), r.args(), r.ok(), data, r.error(), r.ms());
        }
    }
```

**`mutated` 这个字段解决了一个真实 bug**：下单成功但前端列表没刷新。
现在前端拿到 `mutated:true` 就立刻重拉订单表：

```javascript
// user_front/app.js
addMessage("bot", data.reply, data.steps, "意图 " + data.intent + " · " + data.latencyMs + "ms");
// 只要这一轮动过库（下单/取消/转人工），立刻刷新订单表，避免"刚创建却没同步"
if (data.mutated || /已创建订单|已取消/.test(data.reply || "")) loadOrders();
```

而 `mutated` 的判定是有细节的——`create_order` 在"缺字段/等确认"阶段不算写库：

```java
public static boolean anyMutation(List<Step> steps) {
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
```

### 9.2 前端"工具调用链"（演示时最有说服力的一屏）

```javascript
if (steps && steps.length) {
  const detail = document.createElement("details");
  detail.innerHTML = "<summary>查看工具调用链（" + steps.length + " 步）</summary>";
  const pre = document.createElement("pre");
  pre.textContent = JSON.stringify(steps.map(s => ({
    tool: s.tool, ok: s.ok, args: s.args, ms: s.ms, data: s.data, error: s.error
  })), null, 2);
```

对方看到"它调了 `query_my_orders`、参数 `{country: 德国}`、耗时 42ms、返回 4 条订单"，
比任何介绍都更能说明这不是在"编故事"。

### 9.3 落库审计

```java
repo.insertLog(sessionId, actor, message, resp.intent(),
        mapper.writeValueAsString(resp.steps().stream()
                .map(s -> Map.of("tool", s.tool(), "ok", s.ok())).toList()),
        resp.reply(), resp.ok(), resp.latencyMs());
```

后台"调用日志"标签就是这张表：谁、问了什么、意图、调了哪些工具、耗时、成没成。

---

## 10. 数据与状态机：Agent 干活的对象

Agent 的"手"最终落在数据库上，所以状态机必须先在代码里定清楚。

`agent/Catalog.java`（节选）：

```java
public static final List<String> STATUSES = List.of(
        "待发货", "已发货", "运输中", "清关中", "派送中", "已签收", "已取消", "物流暂停");

/** 未完结、可被批量改动的状态。已签收/已取消是终态，不允许批量改。 */
public static final List<String> ACTIVE_STATUSES = List.of(
        "待发货", "已发货", "运输中", "清关中", "派送中");
```

订单号生成（`Repo.createOrder`，节选）：

```java
long n = countOrders(OrdersFilter.of());
for (int i = 0; i < 200; i++) {
    String no = "CBX20261130" + String.format("%03d", n + 1 + i);
    if (order(no) == null) {
        jdbc.update("insert into orders(order_no,customer_name,...) values(...)", ...);
        addTrack(no, "订单已创建，等待仓库出库", "系统");
        return no;
    }
}
throw new IllegalStateException("订单号生成失败");
```

**为什么"count+1 再查重循环"**？因为并发下 `count(*)+1` 可能撞号。
演示规模用"最后一位递增 + 查重 + 最多重试 200 次"就够了；生产应换成序列号表或 UUID+业务前缀。

取消操作的原子性靠 SQL 条件完成，而不是先查后改：

```java
public boolean cancelOrder(String orderNo) {
    int updated = jdbc.update(
            "update orders set ship_status = '已取消' where order_no = ? and ship_status = '待发货'", orderNo);
    if (updated > 0) addTrack(orderNo, "订单已取消，客户主动撤单", "系统");
    return updated > 0;
}
```

`where ... and ship_status='待发货'` 这一句同时承担了"状态校验"和"并发安全"——两个客户端同时取消，只有一个 `updated==1`。

---

## 11. 测试方法论：怎么证明 Agent"干得对"

这是整个项目**最值得讲的部分**：LLM 输出不稳定，怎么测？

### 11.1 核心思想：不看它说什么，看它做什么

一句"已为您创建订单"没有任何意义——要看**数据库里到底有没有这票单**。所以每条用例都是三重断言：

```
① 工具断言：steps 里出现了期望的工具（或明确禁止某个工具）
② 文本断言：回复里出现关键信息（尽量宽松，支持 OR）
③ 数据库断言：订单数增量 / 状态 / 政策正文 / 工单增量（硬指标）
```

`back/tests/e2e_test.py`（节选）：

```python
def check_keywords(keywords, reply):
    reply = reply or ""
    missing = []
    for k in keywords:
        if k.startswith("|"):
            alts = [a for a in k[1:].split("|") if a]     # "|待发货|创建成功" → OR
            if not any(a in reply for a in alts):
                missing.append("（%s）" % " / ".join(alts))
        elif k not in reply:
            missing.append(k)
    return (not missing), ("缺少关键词 %s" % missing if missing else "关键词齐全 %s" % keywords)


def check_tool(expect_tool, steps):
    used = [s.get("tool") for s in (steps or [])]
    if expect_tool.startswith("!"):
        return (expect_tool[1:] not in used), "禁止调用 %s，实际 %s" % (expect_tool[1:], used or "无")
    options = [o for o in expect_tool.split("|") if o]     # "query_order|cancel_order" → 任一
    return bool([o for o in options if o in used]), "期望工具 %s，实际 %s" % (" / ".join(options), used or "无")
```

数据库断言的写法（订单数增量）：

```python
if t == "count_delta":
    after = count_orders(**chk.get("filter", {}))
    exp = chk.get("expect", 0)
    got = after - before
    return got == exp, "订单数增量 %s（期望 %s，前 %s 后 %s）" % (got, exp, before, after)
```

用例存在**数据库里**（`nl_test_samples` 表），不是硬编码在脚本里：

```sql
INSERT INTO nl_test_samples(scene,category,input_text,expect_tool,expect_keywords,db_check,note)
VALUES('user','create_order','帮我下单 蓝牙耳机 2件 …','create_order',
       '["|待发货|创建成功|下单成功"]',
       '{"type":"count_delta","filter":{"customer_name":"欧德阳"},"expect":1}','标准下单');
```

好处：改用例不用改代码；测试结果写回 `last_pass`，后台"测试结果"页直接看；事后还能拿这张表当"回归样本库"。

### 11.2 全流程

```python
# 1) 起服务（没有就起）
proc = ensure_server()
# 2) 重置到种子状态
http("POST", "/api/test/reset", timeout=60)
# 3) 逐条样本：独立 sessionId → 真实模型 → 三重断言
for c in cases:
    before = snapshot(chk)
    code, resp = chat("e2e-%s-%s" % (c["scene"], c["id"]), c["input_text"], scene=c["scene"])
    ...
# 4) 17 项基础功能：页面、接口、越权 403、MCP、水杯四轮确认、批量护栏、RAG 双路对比与门槛…
```

当前结果：**44 条对话样本 + 17 项基础功能 = 61 / 61 通过**，跑一轮约 105 秒，消耗 100+ 次模型请求。

### 11.3 成本与取舍

| 方案 | 稳定性 | 成本 | 是否可信 |
|---|---|---|---|
| 只打本地规则、不调模型 | 极高 | 0 | 低：测的不是线上那条路径 |
| 全真实模型 + 宽松断言 + 数据库回证 | 高（当前 100%） | 一轮 100+ 次请求 | 高：测的就是用户会遇到的那条路径 |

**经验**：LLM 的回归测试要"锚在确定性上"。工具调用、数据库副作用是确定的；
措辞是不确定的，所以措辞只做"至少包含某个关键词"的弱断言。

---

## 12. 纯大模型 vs 规则 Planner：一次真实的取舍

本项目先做过"规则 Planner + 大模型双模式、一键切换"，后来**把规则整个删掉**。理由值得讲清楚。

| 维度 | 规则 Planner（已删除） | 纯真实大模型（现在） |
|---|---|---|
| 可复现性 | 每条断言都能稳定复现 | 措辞有漂移，断言要放宽 |
| 成本 | 0 token | 每轮 1~3 次 API 调用 |
| 泛化能力 | 只能覆盖写死的句式（"寄…到…""新建一票"） | 任意口语都能理解 |
| 断网可用 | 可用 | 不可用（明确报错，不假装成功） |
| 代码复杂度 | 两套 Planner + 模式开关 + 两套断言 | 一套 Planner，护栏全在工具层 |
| 面试/演示说服力 | "看起来能用，其实是 if-else" | "真的在用模型做决策" |

**最终选择纯大模型的三个理由：**

1. 规则 Planner 加一条表达就要改代码，泛化成本极高；而业务真正需要的是"随便怎么说都能办"。
2. 双模式会让护栏出现两套实现（一份在规则里、一份在工具里），维护成本翻倍，还容易不一致。
3. 断网降级到规则，本质是"给演示做保险"，但它会掩盖真实问题——线上就是会断，报错要报得清楚。

**什么时候还应该用规则？** 答案不是"永远不用"，而是：
- 意图空间很小、句式固定（比如只有"查单/取消"两个动作）；
- 绝对不能出错的合规前置校验（此时规则应该是**兜底闸门**，和工具护栏而不是和模型竞争）；
- 需要极低延迟、极低成本的批量处理。

---

## 13. 踩坑清单（都是真踩过的）

按"现象 → 根因 → 修法"记录，可以直接当排障索引。

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | 用户问"我发往德国的订单"，回答成了《欧洲清关政策》 | 意图判定把"德国"当政策关键词 | 政策只在政策类问题触发；订单类先走 `query_my_orders` |
| 2 | 下单后订单列表没刷新 | 前端只在固定文案时刷新 | 后端加 `mutated`，前端据此重拉 |
| 3 | 用户回"确认，材质 304"，模型又调 `create_order` 生成新草稿 | 多轮里模型倾向"重新收集" | prompt 明确"确认/材质即确认"；`confirm_order` 支持省略 `draft_id`（服务端退回最近一版草稿） |
| 4 | 蓝牙耳机（带电普货）被政策条款挡住不肯下单 | 模型自己搜到"带电需 UN38.3"就主动劝退 | prompt：硬判断交给工具；`create_order` 对普通带电品放行 |
| 5 | 模型把 `quantity` 传成 `"2"` | JSON schema 的 integer 只是建议 | 工具层 `num()` 强转 |
| 6 | 水杯流程在"只补材质"那轮就落库了 | prompt 把"补材质"也当成确认 | prompt 区分"补材质(更新草稿)" vs "表态同意(confirm_order)" |
| 7 | 一批样本共用 session，追问互相污染 | 草稿挂在会话里 | 每条样本独立 `sessionId` |
| 8 | 只塞 assistant 回复给模型，追问开始发飘 | 上下文缺 user 消息，无法配对 | `history` + `historyReplies` 成对回放最近 6 对 |
| 9 | 测试里"期望工具=无"的用例全挂 | 模型会调只读工具（如 `admin_query_orders`）了解情况 | 断言改成"禁止调用写库工具"（`!batch_update_status`） |
| 10 | 答案里写"10-15"但测试断言失败 | 模型把连字符渲染成 en dash（`10–15`） | 关键词支持 OR："10-15 或 10–15"任意一个命中即可 |
| 11 | MCP 客户端一直等不到回包 | Server 没 `flush()`，或把 notification 也回了包 | `stdout.flush()`；`id==None` 直接跳过 |
| 12 | 无范围批量把全表改了 | 只靠 prompt 说"要范围" | 工具层 `describe()=="全部订单"` 直接抛错 |
| 13 | 加了向量路，hybrid 行为却和纯 BM25 一模一样 | 沿用 `min-similarity: 0.55`，但 hash 向量余弦全在 0.08~0.38，向量路被整条滤空 | 门槛按 provider 分开：语义 0.55 / 哈希 0.22（第 7.9 节） |
| 14 | 低置信用例突然失败，检索明明没变 | 模型换了措辞："超出**了**我的服务范围" | 断言卡语义意图（"超出"），不卡某次措辞（第 7.10 节） |

---

## 14. 动手练习

按难度递增，每个都能在本项目里直接改：

**练习 1（30 分钟）：加一个工具**
在 `UserTools.register()` 里加 `eta_query`：按"订单号"返回预计时效（数据在 `orders.eta`）。
注意三件事：schema 声明、参数 `str()` 归一、返回结构里带 `found` 字段。

**练习 2（1 小时）：给工具加护栏**
给 `create_order` 加一条"同一手机号 24 小时内最多 3 单"的限制，返回 `status:"too_many"`。
然后在 `nl_test_samples` 里加一条样本，断言 `count_delta = 0`。

**练习 3（半天）：换检索方案**
把 `PolicyIndex.search()` 换成"embedding + 余弦相似度"（可以先用本地小模型或云 API），
保持 `search(query, topK, minCoverage)` 签名不变，跑一遍 `tests/e2e_test.py` 看 RAG 类用例是否还过。

**练习 4（半天）：接第二个 MCP Server**
照着 `waybill_mcp_server.py` 写一个 `quote_mcp_server.py` 提供"运费试算"，在 `McpClient` 里再拉一个子进程。
重点体会"一个 Client 管多个 Server"时 `pending` 表怎么按 id 隔离。

**练习 5（1 天）：做一个评测集**
把 `nl_test_samples` 扩到 100 条，覆盖同义表达（"到哪儿了 / 现在什么状态 / 走哪了"），
统计每种表达的成功率——这就是最朴素的 Agent 评测。

---

## 15. 术语速查

| 术语 | 在这份代码里的对应 |
|---|---|
| **Function Calling / 工具调用** | `tools` 声明 + 模型返回 `tool_calls` + `role:"tool"` 回填（第 2 节） |
| **Agent Loop** | `LlmPlanner.handle()` 里的 `for (round < MAX_ROUNDS)`（第 2 节） |
| **Tool / 工具** | `agent/Tool.java`：name + description + schema + fn（第 3 节） |
| **护栏 / Guardrail** | 工具内返回 `need_fields`/`banned`/`over_limit`、批量红线（第 4 节） |
| **Draft / 草稿单** | `UserTools.pendingOrders` + `draft_id`，配合 `confirm_order`（第 4.2 节） |
| **上下文回放** | `SessionMemory.history` + `historyReplies` 成对拼接（第 5 节） |
| **System Prompt** | `LlmPlanner.systemPrompt(actor)`，分段的"纪律清单"（第 6 节） |
| **RAG** | `rag/PolicyService.java`：切片 → 词法/向量双索引 → 混合检索（第 7 节） |
| **Chunk / 切片** | `PolicyIndex.chunk()`，420 字上限（第 7.3 节） |
| **BM25** | `K1=1.2, B=0.75` 的打分公式（第 7.4 节） |
| **Coverage** | 命中词占比，`<0.30` 直接不给结果，防"沾边硬答"（第 7.4 节） |
| **Hybrid 检索** | `HybridRetriever`：BM25 + 向量双路召回（第 7.7 节） |
| **RRF** | `fuse()`：`Σ 1/(k+rank)`，k=60，按名次融合（第 7.7 节） |
| **Embedding** | `EmbeddingClient`：hash（离线）/ openai（真语义），失败降级（第 7.8 节） |
| **Min-similarity** | 余弦门槛，按 provider 分开标定（第 7.9 节） |
| **MCP** | `McpClient`（Java）+ `waybill_mcp_server.py`（Python），stdio + JSON-RPC（第 8 节） |
| **降级 / Fallback** | MCP 挂了回退数据库，`source:"db-fallback"`（第 8.4 节） |
| **可观测性** | `ChatResponse.steps`、`mutated`、`agent_logs`（第 9 节） |
| **状态机** | `Catalog.STATUSES` / `ACTIVE_STATUSES`（第 10 节） |
| **回归测试 / 断言** | 工具 + 关键词(OR) + 数据库三重断言（第 11 节） |

---

**最后一句**：Agent 的难点从来不在"调通 API"，而在于
**让模型少做决定、让工具多做决定、让每一步都能被看见和验证**。
这三件事做到了，Agent 才从"会聊天"变成"能干活"。
