# 从零读懂一个 AI Agent（精简版）

> 只讲**一个能干活、可验证的 Agent 是怎么搭起来的**。每节对应项目里的真实代码，边读边打开文件对照。
> 目标读者：有 Java/Python 基础，想搞清 RAG / Function Calling / MCP / Agent 编排怎么落地的人。

## 目录

1. [一次对话的全链路](#1-一次对话的全链路)
2. [Function Calling：Agent 的手脚](#2-function-callingagent-的手脚)
3. [工具层：把能力做成函数](#3-工具层把能力做成函数)
4. [护栏：为什么不能只靠 prompt](#4-护栏为什么不能只靠-prompt)
5. [多轮上下文](#5-多轮上下文)
6. [系统提示：写成纪律清单](#6-系统提示写成纪律清单)
7. [RAG：切片、双路召回、RRF](#7-rag切片双路召回rrf)
8. [MCP：把工具拆成独立进程](#8-mcp把工具拆成独立进程)
9. [可观测性](#9-可观测性)
10. [数据与状态机](#10-数据与状态机)
11. [测试方法论](#11-测试方法论)
12. [踩坑清单](#12-踩坑清单)
13. [动手练习](#13-动手练习)
14. [术语速查](#14-术语速查)

---

## 1. 一次对话的全链路

```
POST /api/chat {sessionId, message}
  ├─ AgentRuntime        取 Session（历史消息、历史回复）
  ├─ LlmPlanner.handle()
  │    ├─ 拼 messages：[system] + 最近 6 对(user→assistant) + 本轮 user
  │    ├─ POST /chat/completions {model, messages, tools, tool_choice:auto, temperature:0}
  │    ├─ 模型要调工具？ ──否──► content 就是回答，结束
  │    │        │是
  │    │        ├─ ToolRegistry.invoke → 真实业务（查库/写库/RAG/MCP）
  │    │        ├─ 把结果以 role:"tool" 回填 messages
  │    │        └─ 再问一次模型（最多 4 轮）
  └─ ChatResponse {reply, steps[], intent, latencyMs, ok, mutated}
```

入口只做参数清洗，真正的编排在 `AgentRuntime`：

```java
public ChatResponse chat(String sessionId, String actor, String message) {
    SessionMemory.Session session = memory.get(sessionId);
    ChatResponse resp = planner.handle(session, actor, message);   // 唯一思考路径
    session.history.add(message);
    session.historyReplies.add(resp.reply());
    repo.insertLog(sessionId, actor, message, resp.intent(), toolsJson(resp), resp.reply(), resp.ok(), resp.latencyMs());
    return resp;
}
```

**Agent 的本质是一个 while 循环**：问模型 → 它说"要调工具" → 你替它调 → 结果还给它 → 再问，直到它不再要工具。

> 为什么不做规则（if/else）兜底？试过，删了。规则会跟 prompt 抢判断权，两边不一致时最难排查；
> 而且"我发往德国的订单"这类句子，规则迟早漏。现在每条样本都走真实大模型，失败就是真失败，没有"假通过"。

---

## 2. Function Calling：Agent 的手脚

协议就是约定：**你声明有哪些工具，模型用 JSON 说"调哪个、参数是什么"**。

```json
{"tools":[{"type":"function","function":{
  "name":"query_my_orders",
  "description":"列出当前登录用户名下的订单，可按目的国家过滤",
  "parameters":{"type":"object","properties":{
    "country":{"type":"string","description":"目的国家，可选"},
    "limit":{"type":"integer","description":"最近多少单，默认 5"}},
    "required":[]}}}]}
```

模型第一轮返回（要调工具）：

```json
{"choices":[{"message":{"role":"assistant","content":"",
  "tool_calls":[{"id":"call_0","type":"function",
    "function":{"name":"query_my_orders","arguments":"{\"country\":\"德国\"}"}}]}}]}
```

注意 `arguments` 是**字符串**（JSON 里套 JSON），不是对象——新手第一个坑。

循环四步（`LlmPlanner.MAX_ROUNDS = 4`）：

```java
for (int round = 0; round < MAX_ROUNDS; round++) {
    JsonNode msg = call(messages).path("choices").path(0).path("message");
    JsonNode calls = msg.path("tool_calls");

    if (!calls.isArray() || calls.isEmpty()) {                     // ① 不要工具 = 结束
        return new ChatResponse(sid, actor, "LLM", msg.path("content").asText(""), steps, ...);
    }
    messages.add(Map.of("role", "assistant", "content", "", "tool_calls", calls));  // ② 回填

    for (JsonNode tc : calls) {
        Map<String, Object> args = mapper.readValue(tc.at("/function/arguments").asText("{}"), Map.class); // ③ 字符串→对象
        ToolResult r = registry.invoke(new Action(tc.at("/function/name").asText(), args));                 // ④ 干活
        messages.add(Map.of("role", "tool", "tool_call_id", tc.path("id").asText(),
                "content", r.ok() ? write(r.data()) : write(Map.of("error", r.error())));
    }
}
```

四个必须记住的细节：

1. **`assistant` 的 `tool_calls` 必须回填**，否则模型下一轮不认账，会以为调用失败。
2. **`role:"tool"` 必须带 `tool_call_id`**，多工具并行靠它配对。
3. **工具出错也要回给模型**（`{"error": ...}`），不是抛 500——模型看到错误能改写参数或转人工。
4. **必须有轮次上限**，否则"反复要工具"会烧钱卡死；超限返回 `LLM_LIMIT`。

`temperature: 0`：参数抽取是确定性任务，不是创作；这也是回归测试能稳定跑的前提。

---

## 3. 工具层：把能力做成函数

一个 `Tool` = 名字 + 给模型看的描述 + JSON Schema + 真正执行的 lambda：

```java
public class Tool {
    private final String name, description;
    private final Map<String, Object> schema;
    private final Function<Map<String, Object>, Object> fn;
}
```

注册（各 `@Component` 在 `@PostConstruct` 里交到 `ToolRegistry`）：

```java
registry.register(new Tool("query_my_orders",
        "列出当前登录用户名下的订单，可按目的国家过滤",
        schema(props("country", param("string", "目的国家，可选"),
                    "limit", param("integer", "最近多少单，默认 5")), List.of()),
        this::queryMyOrders));
```

统一执行，一次调用交出五样东西：工具名、参数、结果、耗时、成败：

```java
public ToolResult invoke(Action a) {
    Tool t = tools.get(a.tool());
    if (t == null) return ToolResult.failure(a.tool(), a.args(), "未注册的工具", 0);
    long t0 = System.currentTimeMillis();
    try {
        return ToolResult.success(a.tool(), a.args(), t.fn().apply(a.args()), System.currentTimeMillis() - t0);
    } catch (Exception e) {
        return ToolResult.failure(a.tool(), a.args(), e.getMessage(), System.currentTimeMillis() - t0);
    }
}
```

**工具层是能力边界，不是业务实现**：只做声明、校验、兜底三件事。

### 参数归一：模型的数字不一定是数字

JSON Schema 对模型只是**建议**。实测它常传 `"quantity": "2"`、`"limit": "5"`，甚至字面 `"null"`。
所以每个工具类都有一对私有小方法（不是某个项目特有，是**所有接大模型的工具层都需要**）：

```java
private String str(Map<String, Object> args, String key) {
    Object v = args.get(key);
    if (v == null) return null;
    String s = String.valueOf(v).trim();
    return s.isEmpty() || "null".equals(s) ? null : s;
}

private double num(Map<String, Object> args, String key, double def) {
    Object v = args.get(key);
    if (v instanceof Number n) return n.doubleValue();
    if (v != null) try { return Double.parseDouble(String.valueOf(v).trim()); } catch (NumberFormatException ignore) {}
    return def;
}
```

不做的后果很直接：`(int) args.get("quantity")` → `ClassCastException` → 工具 500。

---

## 4. 护栏：为什么不能只靠 prompt

prompt 只管"模型想怎么做"，护栏管"系统允许做什么"。四类护栏，全在工具层：

| 类型 | 例子 | 落点 |
|---|---|---|
| 硬拦截 | 锂电池/香水、目的国不支持、单笔 >200 件 | 工具返回 `banned`/`over_limit`，模型只能照实说 |
| 信息完整性 | 下单 9 项缺哪项 | 返回 `need_fields`，前端引导补 |
| 草稿确认 | 先 `create_order` 出草稿，再 `confirm_order` 落库 | `pendingOrders` + `draft_id` |
| 批量红线 | 无范围批量、取消不带原状态 | `describe()=="全部订单"` 直接抛错 |

草稿确认的关键是"两段式"：

```java
// create_order：只生成草稿，不写库
String draftId = UUID.randomUUID().toString().substring(0, 8);
pending.put(draftId, draft);
return Map.of("status", "draft", "draft_id", draftId, "summary", summary(draft));

// confirm_order：只有这一步才落库
Map<String, Object> d = pending.remove(draftId == null ? lastDraftId : draftId);
String orderNo = repo.createOrder(d);
return Map.of("status", "created", "order_no", orderNo);
```

**防幻觉**是另一条底线：政策检索没过门槛就返回空，模型必须回答"没有检索到相关条款，不做推测"。
实测问"你们公司在哪上市"，是空的；不是靠模型自觉，是**检索层先不给它原料**。

---

## 5. 多轮上下文

只回放最近 6 对，且 **user 与 assistant 成对**：

```java
int pairs = Math.min(session.history.size(), session.historyReplies.size());
for (int i = Math.max(0, pairs - HISTORY_PAIRS); i < pairs; i++) {
    messages.add(Map.of("role", "user", "content", session.history.get(i)));
    messages.add(Map.of("role", "assistant", "content", session.historyReplies.get(i)));
}
```

三个坑：

- **只塞 assistant 回复**会让模型失去提问上下文，追问开始发飘；
- **回放太长**既费钱又会让旧话题干扰当前问题，6 对是经验值；
- **测试样本必须各自独立 sessionId**，否则草稿、历史互相污染（踩过）。

---

## 6. 系统提示：写成纪律清单

不要写"你是一个专业的助手"，要写**可检查的规则**：

| 类别 | 写法示例 |
|---|---|
| 不许编 | 订单号/时效/金额只能来自工具结果 |
| 顺序 | 政策类问题必须先 `search_policy` |
| 完整性 | 下单 9 项没收齐不许 `create_order` |
| 边界 | 批量操作必须有范围；取消必须带原状态 |
| 失败 | 工具报错要如实转述，不许装作成功 |

一句原则：**让模型少做决定，让工具多做决定**。模型擅长"理解人话 + 选工具"，不擅长"记住 9 个字段 + 判断合规"。

---

## 7. RAG：切片、双路召回、RRF

### 7.1 切片 + BM25（词法路）

切片规则：按空行分段 → 长段按句号切 → 合并到 ≤420 字。8 篇政策 → 16 个片段。

中文用**字符二元组**（`"欧洲清关"` → `欧洲 / 洲清 / 清关`），再算 BM25（k1=1.2, b=0.75）：

```java
double idf = Math.log(1 + (n - df + 0.5) / (df + 0.5));
score += idf * (tf * (K1 + 1)) / (tf + K1 * (1 - B + B * d.len / avgLen));
double coverage = (double) matched / qSet.size();     // 命中词占问题的比例
if (coverage >= 0.30 && score > 0) hits.add(...);     // 门槛：防止"沾边硬答"
```

16 个片段直接暴力扫描，O(片段数 × 查询词数)，毫秒级——**这个规模不需要倒排索引**。

### 7.2 双路召回 + RRF 融合

```
query ──┬─ BM25 topN（词法：字面重合） ──┐
        └─ 向量 topN（语义：余弦）  ──────┴─ RRF(k=60) ── topK 给模型
```

为什么融合**名次**不融合**分数**：BM25 分数无界、余弦固定在 [-1,1]，量纲不可比。

\[
\text{score}(d) = \sum_{i \in \{\text{bm25},\ \text{vector}\}} \frac{1}{k + \text{rank}_i(d)},\quad k = 60
\]

k=60 用来压平名次差（1/61 vs 1/65，不会一家独大）。融合前提是**两路片段边界一致**，所以向量索引复用词法路的切块：

```java
private List<PolicyIndex.Hit> fuse(List<PolicyIndex.Hit> lex, List<VectorIndex.Hit> vec) {
    Map<String, Double> score = new LinkedHashMap<>();
    for (int i = 0; i < lex.size(); i++)
        score.merge(lex.get(i).docKey() + "\u0001" + lex.get(i).chunk(), 1.0 / (k + i + 1), Double::sum);
    for (int i = 0; i < vec.size(); i++)
        score.merge(vec.get(i).docKey() + "\u0001" + vec.get(i).chunk(), 1.0 / (k + i + 1), Double::sum);
    // 按分数倒序 → 两路都排第一的片段分数翻倍（≈2/61）
}
```

`app.rag.mode` 支持 `bm25 / vector / hybrid` 三态，方便做消融实验。

### 7.3 向量从哪来 + 落库

真正的难点不是算法，是**向量从哪来**：

| 来源 | 结论 |
|---|---|
| DeepSeek | ❌ 官方只有 chat，没有 `/embeddings` 端点 |
| 阿里百炼 | ✅ OpenAI 兼容，`text-embedding-v4`（1024 维，0.5 元/百万 token） |
| 火山方舟 | ✅ `doubao-embedding-*`（2048 维） |

`EmbeddingClient` 两种 provider，一个开关：

```java
public boolean semantic() { return "openai".equals(provider()); }
```

- `hash`：离线特征哈希（token → 槽位 + 符号，L2 归一化）。**本质仍是词法余弦，没有语义能力**，只用于保证断网可跑；
- `openai`：OpenAI 兼容 `/embeddings`，按 10 条一批，失败自动降级 hash 且**不写缓存**（否则恢复联网后还拿到假向量）。

**向量落库**（内存缓存在重启时不会保留，重启就要重新计算、重新计费）：

```sql
CREATE TABLE policy_vectors (
  text_hash TEXT, model TEXT, doc_key TEXT, chunk_no INTEGER,
  dim INTEGER, vec BLOB, updated_at TEXT,
  PRIMARY KEY (text_hash, model)
);
```

三个设计决定：① 键用**文本哈希**而非 `doc_key+chunk_no`（政策改一个字会整体重切，只有变过的片段该失效）；
② 键里带 **model**（hash-512 与 text-embedding-v4 是两套空间，混用余弦就是垃圾）；
③ **降级产物不入库**（否则下次联网会读到上次失败的"假语义向量"）。

实测：首次启动 `computed=16`，重启 `loaded_from_db=16 / computed=0`（0 次调用），改一篇政策后 `15/1`。

### 7.4 门槛必须标定，不能抄常数

第一版沿用"余弦 ≥ 0.55"，结果 hybrid 行为**和纯 BM25 一样**——hash 向量余弦全挤在 0.08~0.38，向量路被整条滤空。

| 向量类型 | 实测区间 | 门槛 |
|---|---|---|
| 真 embedding（v4） | 相关 0.49~0.83，无关 ≤0.363 | **0.50** |
| 离线哈希 | 0.08~0.38 | 0.22 |

```java
public double gate() {
    return embedder.semantic() ? props.getRag().getMinSimilarity()   // 0.50
                               : props.getRag().getHashMinSimilarity(); // 0.22
}
```

关键对比：问"**里面装着电芯的小盒子能寄出国吗**"，BM25 最高 coverage 只有 0.14（不过门槛），
向量 0.668 命中 `policy-battery` —— 一句话里没有任何"电池/UN38.3"字样，纯语义召回的收益就在这里。
而"你们公司在哪上市"最高 0.363，被正确挡掉。

### 7.5 两个诊断接口

```java
@GetMapping("/rag/compare")  // 一条 query：bm25 / vector / hybrid 三路排序 + 门槛判定
@GetMapping("/rag/status")   // mode、索引规模、embedding provider/dim/error、落库命中数
```

`compare()` 对两路都用**不设门槛**的 `raw()` 取 top5，只额外标 `pass_gate`——这样才能看见"被门槛挡掉的候选"。
后台还有「检索对比」页，三列并排、未过门槛的条目置灰。

### 7.6 这套方案的边界

| 项 | 状态 |
|---|---|
| 双路召回 + RRF | ✅ |
| 向量检索 | ✅ 暴力精确余弦（16 片段够用） |
| 向量落库 | ✅ SQLite，重启 0 次调用 |
| Cross-encoder 重排 | ❌ 需要 rerank API 或本地模型，下一步 |
| 向量库（pgvector/Milvus） | ❌ 刻意不做，这个规模只增加运维成本 |

---

## 8. MCP：把工具拆成独立进程

> **MCP = 工具提供方与 Agent 运行方之间的标准协议。** 工具不再长在 Agent 代码里，而是独立 Server。

项目只把 `track_waybill` 做成 MCP（Python 子进程），其余工具留在进程内——正好对比两种方式。

传输 **stdio**，协议 **JSON-RPC 2.0**，一行一条消息：

```python
for line in sys.stdin:
    msg = json.loads(line)
    resp = handle(msg)
    if resp is None: continue                       # 通知类消息（无 id）不回包
    sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
    sys.stdout.flush()                              # ★ 不 flush，客户端永远等不到
```

三个方法就够（`initialize` / `tools/list` / `tools/call`），版本号 `2025-06-18`；
返回体按规范包成 `{"content":[{"type":"text","text":"..."}], "isError":false}`。

四个坑：**必须 flush**；**无 `id` 的消息不能回包**；**只读连库**（`?mode=ro`，避免 Agent 侧写库）；
**错误也要返回 content**，别让客户端解析炸掉。

Java 侧 `McpClient` 做标准 Client：握手 → 列工具 → 调用；MCP 挂了就回退数据库并标 `source:"db-fallback"`。

---

## 9. 可观测性

| 出口 | 内容 | 用途 |
|---|---|---|
| `ChatResponse.steps` | 每次工具调用的 name/args/ok/ms/data | 前端「工具调用链」展开 |
| `mutated` | 本轮有没有写库 | 前端据此立即刷新订单表 |
| `agent_logs` | 会话、输入、意图、工具、回复、耗时 | 审计与排障 |
| `/api/health` | llm/embedding/mcp 状态 | 一眼看"是不是满血" |

原则：**Agent 的每一步都要能被看见**，否则答错时你无法判断是检索没召回、工具没调、还是模型编的。

---

## 10. 数据与状态机

- SQLite 单文件（`back/logistics.db`），启动自动建表 + 灌种子（40 单 / 8 篇政策 / 44 条样本）。
- 订单状态集中在 `Catalog.STATUSES`，批量操作只能落在 `ACTIVE_STATUSES` 内。
- 政策有 `version`，运营改一次 +1，`reindex()` 立刻生效，无需重启。

---

## 11. 测试方法论

三层断言，缺一层就会"看着通过其实错了"：

| 断言 | 检查什么 |
|---|---|
| 工具 | 该调的调了（`a|b` 表示任一）、不该调的没调（`!batch_update_status`） |
| 关键词 | 回答里有该有的信息（`|` 表示 OR） |
| 数据库 | 订单真的建了/状态真的改了（JSON 校验规则） |

当前规模：**44 条对话样本 + 17 项基础功能 = 61 / 61**，一次跑约 100 秒、消耗 100+ 次真实模型请求。

两条实战教训：

1. **别卡措辞**。"低置信不瞎编"那条曾因模型说"超出**了**我的服务范围"而失败——断言要卡语义意图（"超出"），不是某次生成的字面。
2. **别假设模型不调只读工具**。"期望工具=无"的用例里模型常调 `admin_query_orders` 先了解情况，断言应改成"禁止调用写库工具"。

---

## 12. 踩坑清单

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | 问"发往德国的订单"答成清关政策 | 意图把国家当政策关键词 | 政策只在政策类问题触发 |
| 2 | 下单后列表不刷新 | 前端靠文案猜 | 后端返回 `mutated` |
| 3 | 用户说"确认，材质 304"，模型又建新草稿 | 模型倾向重新收集 | prompt 明确"确认/补材质"语义 + `confirm_order` 可省 draft_id |
| 4 | 蓝牙耳机被政策劝退 | 模型自己搜到"带电需 UN38.3"就拦截 | 硬判断交给工具，普通带电放行 |
| 5 | `quantity` 传成 `"2"` 报 ClassCast | JSON Schema 只是建议 | 工具层 `num()`/`str()` 归一 |
| 6 | 只补材质那轮就落库 | prompt 把"补材质"当确认 | 区分"更新草稿" vs "表态同意" |
| 7 | 样本互相污染 | 共用 session | 每条样本独立 sessionId |
| 8 | 追问发飘 | 只回放 assistant | history + replies 成对回放 6 对 |
| 9 | MCP 客户端一直等 | 没 flush / 把通知也回包 | `stdout.flush()`，`id==None` 跳过 |
| 10 | 无范围批量改全表 | 只靠 prompt 约束 | 工具层直接拒绝 |
| 11 | 加向量路后 hybrid 等于 BM25 | 门槛 0.55 高于 hash 余弦分布 | 门槛按 provider 分开标定 |
| 12 | 断言全挂但功能正常 | 模型换了措辞 | 断言卡语义意图 |

---

## 13. 动手练习

1. **加一个工具（30 分钟）**：`eta_query`，按订单号返回 `orders.eta`。注意 schema、参数归一、返回 `found` 字段。
2. **加一条护栏（1 小时）**：同一手机号 24 小时最多 3 单，超限返回 `status:"too_many"`。
3. **量化检索（2 小时）**：把 `mode` 依次设为 `bm25`/`vector`/`hybrid`，用 `/api/rag/compare` 记录 10 条 query 的排序差异，写一页结论。

---

## 14. 术语速查

| 术语 | 对应代码 |
|---|---|
| Agent Loop | `LlmPlanner.handle()` 的 `for (round < MAX_ROUNDS)` |
| Tool | `agent/Tool.java`：name + description + schema + fn |
| 护栏 | 工具内 `need_fields` / `banned` / `over_limit` + 批量红线 |
| 草稿单 | `UserTools.pendingOrders` + `draft_id` → `confirm_order` |
| 上下文回放 | `SessionMemory.history` / `historyReplies` 成对 |
| BM25 | `PolicyIndex.search()`，k1=1.2 / b=0.75，coverage ≥ 0.30 |
| 切片 | `PolicyIndex.chunk()`，≤420 字 |
| Hybrid 检索 | `HybridRetriever`：两路召回 + `fuse()` |
| RRF | `Σ 1/(k+rank)`，k=60 |
| Embedding | `EmbeddingClient`：hash（离线）/ openai（真语义） |
| 向量落库 | `policy_vectors`，键 = 文本哈希 + 模型 |
| MCP | `McpClient` + `waybill_mcp_server.py`，stdio + JSON-RPC 2.0 |

---

**最后一句**：Agent 的难点从来不在"调通 API"，而在于
**让模型少做决定、让工具多做决定、让每一步都能被看见和验证**。
这三件事做到了，Agent 才从"会聊天"变成"能干活"。
