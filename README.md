# 跨境物流 Agent 演示项目（AI 全栈 · 单机版）

一个不依赖云、不需要登录、`mvn package` + 一条 Python 脚本就能跑通全链路的 AI Agent 演示项目。
目标很明确：把 **RAG、Function Calling、AI Agent 编排、MCP** 这四个概念在一个真实业务闭环（跨境物流）里落地，
并且用 **可回查数据库的自动化测试** 证明它不是"会聊天"，而是"能干活且干得对"。

- 用户端：默认用户 **欧德阳**，自然语言下单 / 查订单 / 查轨迹 / 问政策 / 取消 / 转人工
- 厂家后台：条件查询、统计、**Agent 批量改状态**（"把张三所有发到欧洲的货全部停了"）、**Agent 上传替换物流政策**
- 数据层：SQLite（放弃 H2，零安装）
- 大模型：**DeepSeek（OpenAI 兼容 Function Calling）是唯一思考路径**，没有离线规则兜底；断网/欠费会明确报错，不会假装成功

> 配套教材：**[`Agent技术讲解手册.md`](./Agent技术讲解手册.md)** —— 按"一次对话到底发生了什么"的链路，把 Function Calling、工具护栏、多轮上下文、RAG/BM25、MCP、可观测性、测试方法论逐节讲透，每节都带真实代码，适合分享给同事学习。

---

## 一、目录结构

```
ai agent test/
├── back/                        # 后端（Spring Boot 3.3.4 + SQLite）
│   ├── pom.xml
│   ├── src/main/java/com/demo/logistics/
│   │   ├── agent/               # Agent 运行时、工具注册表、会话记忆、消息模型
│   │   │   ├── AgentRuntime.java        # 决策 → 执行 → 表达 的主循环
│   │   │   ├── Tool.java / ToolRegistry.java
│   │   │   ├── plan/UserPlanner.java    # 用户端意图/槽位抽取
│   │   │   ├── plan/AdminPlanner.java   # 运营端批处理/政策/查询
│   │   │   ├── plan/LlmPlanner.java     # 可选：真实大模型 Function Calling
│   │   │   └── tools/                   # UserTools / AdminTools / PolicyTools / McpTools
│   │   ├── rag/                 # 切片 + BM25 词法路 + 向量语义路 + RRF 融合
│   │   ├── mcp/                 # MCP Client（stdio，JSON-RPC）
│   │   ├── db/                  # Repo、OrdersFilter、DbInit
│   │   └── api/                 # Chat / Data / Test 三组接口
│   ├── mcp/waybill_mcp_server.py        # 独立 MCP Server（Python，仅标准库）
│   ├── src/main/resources/
│   │   ├── schema.sql           # 9 张表
│   │   ├── seed.sql             # 种子数据（脚本生成）
│   │   └── policies/*.md        # 8 篇物流政策（启动时入库并建索引）
│   ├── tools/gen_seed.py        # 数据生成器（订单/轨迹/测试样本）
│   └── tests/e2e_test.py        # 端到端测试（一条命令跑通）
├── front/                       # 厂家运营后台（纯静态，无构建）
└── user_front/                  # 用户端（纯静态，无构建）
```

两个前端由后端直接挂载：`/admin/** → front`，`/user/** → user_front`，改完刷新即可，不需要 npm。

---

## 二、快速开始

**环境**：JDK 17+（本机用 JDK 19）、Maven 3.9+、Python 3.9+（MCP Server 只用标准库）

**第一步：配置密钥（不要写进 yml）**

```bash
cd "ai agent test/back"
cp application-local.example.yml application-local.yml   # Windows: copy application-local.example.yml application-local.yml
```

然后编辑 `application-local.yml`（已在 `.gitignore` 里排除）：

```yaml
app:
  llm:
    api-key: sk-xxx            # DeepSeek
  embeddings:
    provider: openai           # 不填则默认 hash（离线、无语义，也能跑）
    model: text-embedding-v4   # 阿里百炼；方舟填 doubao-embedding-*
    api-key: sk-xxx
```

也可以完全不建这个文件，改用环境变量 `LLM_API_KEY` / `EMBEDDING_API_KEY`（优先级更高）。
两个都没配时：LLM 会以 `agentMode=unconfigured` 启动（对话直接报未配置），embedding 自动回退 hash。

```bash
cd "ai agent test/back"
mvn -DskipTests package
java -Dfile.encoding=UTF-8 -jar target/logistics-agent-1.0.0.jar
```

- 用户端 <http://127.0.0.1:8080/user/index.html>
- 厂家后台 <http://127.0.0.1:8080/admin/index.html>
- 健康检查 <http://127.0.0.1:8080/api/health>（能看到 MCP 是否连上、政策片段数）

**跑测试**（自动起服务、重置数据、跑 44 条对话 + 17 项基础功能，全部走真实大模型）：

```bash
cd "ai agent test/back"
python tests/e2e_test.py
```

> 首次启动会自动建表、灌种子数据、把 `resources/policies/*.md` 写入数据库并建 RAG 索引。
> 想恢复初始数据：后台左下角「重置演示数据」，或 `POST /api/test/reset`。

---

## 三、数据（SQLite，`back/logistics.db`）

| 表 | 内容 | 行数 |
|---|---|---|
| `users` | 欧德阳（测试用户）+ 11 个客户 + 1 个运营 | 13 |
| `orders` | 20 条欧德阳订单 + 20 条其他客户订单，覆盖待发货/已发货/运输中/清关中/派送中/已签收/已取消 | 40 |
| `order_tracks` | 按状态生成的轨迹节点 | 115 |
| `policies` | 清关、带电、液体禁运、时效、理赔、包装、线路覆盖、德国食品接触材料 8 篇 | 8 |
| `policy_chunks` | 政策切片（RAG 索引落库，便于排查） | 16 |
| `policy_vectors` | 片段向量（BLOB，键=`文本哈希+模型`）；重启 0 次 embedding 调用 | 16 / 模型 |
| `nl_test_samples` | 测试对话样本（含期望工具、期望关键词、数据库校验规则） | 44 |
| `tickets` / `agent_logs` | 转人工工单、Agent 调用审计 | 运行时产生 |

**44 条测试样本的分布**：6 条全字段下单、3 条信息缺失追问、4 条硬拦截（锂电池、香水、目的国不支持、超 200 件）、10 条政策问答（含 1 条低置信不编造）、4 条订单/轨迹查询、2 条取消、6 条越界与隐私/投诉转工单、9 条运营批量/查询/统计/政策替换，以及 1 条"政策替换后回归"。数据由 `tools/gen_seed.py` 生成，改完重新执行即可。

**下单字段从"货物+国家+城市"扩到 9 项**：货物、数量、目的国家、目的城市、详细收件地址、收件人/单位、联系电话、取货地址、预约取货时间；缺哪项就追问哪项，多轮补齐后才会建单。

**批量场景特意埋了钩子**：张三 5 单里 4 单发欧洲（1 单已签收）、1 单发美国——所以「把张三发到欧洲的货全部停了」正确结果是 **3 单变物流暂停**，已签收那单不该被动。

---

## 四、Agent 是怎么跑起来的

```
用户消息
  ↓
LlmPlanner                           ← 系统提示 + 历史回放 + Function Calling（最多 4 轮工具循环）
  ↓  LLM 返回 tool_calls → Action{name, args}
ToolRegistry.invoke(tool, args)       ← 统一参数、异常、耗时、审计
  ↓  ToolResult（模型拿真实结果继续推理）
LlmPlanner 二次汇总                   ← 用真实返回数据生成回答，带出处/口径
  ↓
ChatResponse {reply, steps[], intent, latency}  → 前端「工具调用链」可展开
```

设计要点（面试可以直接讲）：

1. **只有一条思考路径**：真实大模型，没有"离线规则 Planner"这种降级开关。`AgentRuntime` 只负责会话、历史和审计日志，决策全部交给 `LlmPlanner`。
2. **模型不可信，护栏就下沉到工具层**：`create_order` 直接返回结构化状态（`need_fields` / `over_limit` / `banned` / `unsupported_country` / `need_confirm`），而不是靠提示词"请模型别乱来"；参数非法时工具自己抛错，模型拿到错误后再解释。
3. **合规确认是两段式工具**：命中食品接触政策时 `create_order` 不落库，只存草稿并返回 `draft_id`（D1/D2…）；用户回复确认后，模型只能调 `confirm_order(draft_id, material?)` 真正写库——避免让模型在多轮里"原样重放 9 个参数"。
4. **上下文是真回放**：每轮把最近 6 对 `user → assistant` 消息成对塞回 messages，而不是只塞 assistant 回复（那样模型看不到自己问过什么）。

### 工具清单（Function Calling）

| 工具 | 归属 | 作用 |
|---|---|---|
| `create_order` | 用户 | 自然语言下单（9 项必填，自动算价、打品类标签）；信息不全返回 `need_fields`，禁运/超量/目的国不支持直接返回结构化拒绝，食品接触类返回 `need_confirm` + `draft_id` |
| `confirm_order` | 用户 | 用 `draft_id` 确认草稿落库，可同时覆盖材质（304 不锈钢等） |
| `query_order` / `query_my_orders` | 用户 | 单笔详情 / 名下订单+状态统计（只允许本人） |
| `cancel_order` | 用户 | 仅待发货可取消，其余给退换货路径 |
| `search_policy` | 公共 | RAG 检索，返回命中片段+出处+相似度 |
| `track_waybill` | 用户 | **走 MCP** 的轨迹查询 |
| `escalate_to_human` | 用户 | 投诉/改地址等越界场景建工单 |
| `admin_query_orders` / `admin_stats` | 运营 | 条件查询 / 按状态、国家统计 |
| `batch_update_status` | 运营 | 批量改状态，**强制要求过滤范围** |
| `replace_policy` | 运营 | 写库 + 重建 RAG 索引 |

### 护栏（这部分比"能调工具"更值钱）

- **越权**：用户端只能查/改欧德阳本人订单，问「张三的订单」直接拒绝并说明隐私口径。
- **无范围批量**：`batch_update_status` 在数据库层就会抛异常，系统提示要求模型先确认范围（"你要停哪个客户/哪条线路"）。
- **不可逆操作**：批量取消必须显式指定原状态（`from_status`），否则工具直接拒绝。
- **终态保护**：批量改状态默认只动 `待发货/已发货/运输中/清关中/派送中`，已签收、已取消不会被误改。
- **不许编**：政策检索覆盖率 < 0.30 就回答"没有检索到相关条款，不做推测"，实测问"你们公司在哪上市"不会瞎编。
- **先提示后执行**：目的国对品类有材质/认证要求的（水杯、陶瓷杯、餐具），先给政策原文摘要并要求确认，未确认前数据库里不会出现这票订单。
- **创建即同步**：`ChatResponse.mutated` 标记这一轮是否真的写了库（`need_confirm` 不算），前端据此立刻重拉订单表，不用手动刷新。
- **模型挂了也不装作成功**：LLM 异常返回 `LLM_ERROR` 并明确"这一轮没有执行任何写库操作"；工具循环超过 4 轮返回 `LLM_LIMIT`。

---

## 五、RAG 实现：双路召回 + RRF 融合

```
query ──┬─ BM25 召回 topN（词法：字面重合） ──┐
        └─ 向量召回 topN（语义：向量余弦） ────┴─ RRF(k=60) 融合 ── top5 给模型
```

- **切片**：按空行分段，长段按句号再切，合并到 420 字以内（8 篇政策 → 16 个片段）。两路索引**共用同一套片段边界**（`PolicyIndex.chunksOf`），否则无法按片段融合。
- **词法路**：中文按**字符二元组**切词 + **BM25**（k1=1.2, b=0.75），门槛 `coverage ≥ 0.30`（命中词占问题的比例）。
- **语义路**：`EmbeddingClient` 把片段和问题都编码成向量，`VectorIndex` 暴力算余弦（16 个片段不值得上向量库），门槛按 provider 分开：
  - `min-similarity: 0.50`（真 embedding 实测：相关 0.49~0.83，无关 ≤0.363）
  - `hash-min-similarity: 0.22`（离线哈希，余弦集中在 0.1~0.4，用 0.50 会把语义路全部过滤掉）
- **融合**：RRF（Reciprocal Rank Fusion），`score(d) = Σ 1/(k + rank_i(d))`，k=60。融合**排名**而不是**分数**——BM25 分数无界、余弦固定在 [-1,1]，量纲不可比。
- **Embedding 两种 provider**（`app.embeddings.provider`）：
  - `hash`（默认）：离线特征哈希，0 成本、确定性，**本质仍是词法余弦，没有真语义能力**，只用于保证断网也能跑通全链路。
  - `openai`：任意 OpenAI 兼容 `/embeddings` 端点（百炼 `text-embedding-v3`、火山方舟 `doubao-embedding`），失败自动回退 hash，不会把服务拖垮。
- **向量落库**：向量存进 SQLite 表 `policy_vectors`（`text_hash + model` 做键，BLOB 存 float[]）。重启不重新调 embedding、断网也能用上次的真语义向量；政策改一个字只会让**真正变过的片段**失效（不是整篇重算）。
- **门槛是防幻觉底线**：两路都没过门槛 → 融合为空 → 模型必须回答"没有检索到相关条款"，实测问"你们公司在哪上市"仍为空。
- **引用**：回答里带《标题》(doc_key v版本)，摘录用 `bestLines` 从命中片段里挑与问题最相关的 3 行。
- **可观测**：`GET /api/rag/compare?query=...` 一次看清三路排序与门槛判定，`GET /api/rag/status` 看 mode/embedding/索引规模；厂家后台新增「检索对比」页直接可视化。

实测（百炼 `text-embedding-v4`，同一问题三路对比）：

| 问题 | BM25 第一名 | 向量第一名 | 融合结果 |
|---|---|---|---|
| 欧洲清关需要准备什么资料 | policy-eu-customs cov=1.00 | policy-eu-customs cos=0.738 | policy-eu-customs（两路同片段 → RRF 翻倍） |
| 充电宝能寄到德国吗 | policy-battery cov=1.00 | policy-battery cos=0.829 | policy-battery |
| **里面装着电芯的小盒子能寄出国吗** | 最高 cov=0.14（**不过门槛**） | policy-battery cos=0.668 | **policy-battery**（纯靠语义召回） |
| 你们公司在哪个城市上市 | 无 | 最高 cos=0.363（不过门槛） | 空 → 模型明说不掌握 |

第三行是关键：这句话和"锂电池/UN38.3"一个词都不重合，BM25 召不回来，语义路把它捞回来了——这就是花钱买 embedding 的实际收益。

切到真语义 embedding 只改几行配置（**key 放 `back/application-local.yml`，不要写进 yml**）：

```yaml
app:
  embeddings:
    provider: openai
    base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
    model: text-embedding-v4        # 方舟则填 doubao-embedding-*
```

> 注：DeepSeek 官方 API 只有 chat，**没有 embeddings 端点**，所以语义路必须外挂别家的 embedding 服务。

---

## 六、MCP：把"查轨迹"拆成独立进程

`back/mcp/waybill_mcp_server.py` 是一个**独立的 MCP Server**（stdio 传输、JSON-RPC 2.0、一行一条消息），只暴露 `track_waybill` 与 `eta_quote` 两个工具，自己只读 SQLite。

Java 侧 `McpClient` 做的是一个标准 MCP Client 该做的事：

```
initialize  →  {protocolVersion: 2025-06-18, clientInfo: logistics-agent}
notifications/initialized
tools/list  →  发现 track_waybill / eta_quote
tools/call  →  {name: "track_waybill", arguments: {waybill_no: "YT7700001507"}}
```

价值点：工具实现方（Python，只读库）和 Agent 运行方（Java）完全解耦，这个 Server 换到 Claude Desktop / Cursor 里也能直接用；MCP 挂了会自动回退数据库直查，并在回复里标注"轨迹来源：数据库兜底"，不会让主流程崩掉。

可以用命令行单独验证它：

```bash
printf '{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}\n' | python mcp/waybill_mcp_server.py logistics.db
```

---

## 七、两个前端

- `user_front`：聊天区 + 快捷示例 + 我的订单列表（点订单直接发起"到哪了"），助手回复下方可展开**工具调用链 JSON**（工具名、参数、返回、耗时），下单成功后订单表自动刷新。
- `front`：概览（状态/国家分布、数据库行数、当前模型）、订单查询（客户/国家/区域/状态/单号）、政策管理（列表 + 编辑器 + 保存即重建索引）、**检索对比（BM25 / 向量 / RRF 三路并排，门槛未过的条目置灰）**、运营 Agent（批量指令 + 调用链 + 批量/政策操作后自动刷新订单与日志）、调用日志、测试结果（44 条样本的通过/失败与最后一次回复）。

均为原生 HTML/CSS/JS，无框架无构建，方便现场直接演示。

---

## 八、测试方案与结果

`tests/e2e_test.py` 的思路是"不看它说了什么，看它做对了什么"，而且**全程真实大模型，没有离线兜底**：

1. 起服务 → `POST /api/test/reset` 回到种子状态（保证可重复跑）。
2. 从**数据库**读 44 条样本（不是脚本里硬编码），逐条按 `scene` 走 `/api/chat` 或 `/api/admin/chat`；每条样本独立 `sessionId`，避免上下文互相污染。
3. 三重断言：**期望工具**在 `steps` 里（支持 `a|b` 任一、`!tool` 禁止调用）+ **期望关键词**命中（支持 `|待发货|创建成功` 这种 OR，因为模型措辞不稳定）+ **回查数据库**（订单数增量、状态、政策正文、工单增量）。
4. 结果回写 `nl_test_samples.last_pass`，后台"测试结果"标签直接可见。
5. 17 项基础功能用例：页面可访问、我的订单/轨迹接口、越权 403、政策列表与上传、数据库总行数≥100、日志落库、条件筛选、多轮记忆（指代"刚才那个订单"）、**水杯合规四轮（追问 → 材质 → 确认后建单 → 字段与材质落库）**、**批量取消缺原状态被拦截**、模式端点只剩只读、MCP 连接与工具发现、**RAG 双路召回对比接口**、**RAG 双路门槛（无关问题必须返回空）**。

**当前 61 / 61 全部通过**（44 条对话 + 17 项基础），报告在 `back/tests/LAST_REPORT.md`。跑一轮会真实消耗 DeepSeek 调用（每条样本 1~3 次 HTTP 往返）。

首轮失败与修复记录（真实过程，面试可讲）：

| 现象 | 根因 | 修复 |
|---|---|---|
| 「给法国巴黎寄一个手机壳，数量1」被当成闲聊 | 只识别"寄…到/往…"句式，且"数量1"没有量词 | 补「寄+货物+目的地」句式判定与 `数量N` 抽取 |
| 「新建一票：鼠标 3个 发往荷兰」未下单 | 触发词表漏了"新建一票" | 补齐触发词 |
| 「帮我把收货地址改一下」进了闲聊 | 关键词写的是"改地址"，口语是"收货地址" | 补同义表述 |
| 两条运营查询工具名对不上 | 测试样本里写的 `admin_query` / `escalate` 与真实工具名不一致 | 统一为 `admin_query_orders` / `escalate_to_human` |
| 「把陈晓发往英国的订单暂停」库里查出 2 单 | 测试脚本把 `customer_name` 直接当接口参数，后端不认 | 测试侧加参数映射（`customer_name → customer`） |
| 未知问题答成寒暄 | 兜底直接走 smalltalk | 改成"寒暄只认招呼语，其余走 RAG，命中不足就明说" |
| 退货政策关键词对不上 | 政策原文是"7 天"（有空格） | 断言改为"7 天" |

第二轮（接入真实模型 + 下单流程真实化）主要改动与踩的坑：

| 改动 / 现象 | 处理 |
|---|---|
| 下单要"更真实"：收件人、电话、地址、取货地址、取货时间 | 必填项扩到 9 项，`SessionMemory.Draft` 承接多轮补槽，缺什么列什么 |
| 追问时把之前的数量重置了 | `extractQty` 改成"只有显式给数量才覆盖"，否则沿用草稿 |
| 「地址」正则把「取货地址」也吃了 | 先剥离取货片段再抽收件地址，并支持「到 XX 仓库」这类口语 |
| 水杯到德国要先提示合规 | 新增政策《德国食品接触材料入境合规要求》+ 工具内 `need_confirm` 闸门，用户确认后才 `policy_confirmed=true` 落库 |
| 单票上限 50 挡住用户例子里的"100 个水杯" | 上限调到 200 件（超过仍转人工），样本同步改成 300 件 |
| 样本串行共用一个 session，追问样本污染下一条 | 每条样本独立 `sessionId` |
| 「创建后订单表上没有」 | 后端补 `mutated` 标记（`need_confirm` 不算写库），两个前端改为按 `mutated` 立刻重拉订单/政策/日志 |

第三轮（彻底纯大模型化，删掉离线规则）的改动与踩的坑：

| 改动 / 现象 | 处理 |
|---|---|
| 删掉 `UserPlanner` / `AdminPlanner` / `PlannedTurn` / `ModeService` 四个类和前端两个「思考模式」按钮，`POST /api/agent/mode` 下线 | 只剩 `LlmPlanner` 一条路径，`GET /api/agent/mode` 变只读 |
| 模型在多轮里"重放 9 个参数"不可靠，水杯确认总失败 | 合规确认改成两段式工具：`create_order` 命中政策只回 `draft_id`，用户确认后调 `confirm_order` 落库 |
| 用户说"确认，材质是 304"，模型却又调了一次 `create_order`，生成新草稿 | 系统提示写明"确认/材质即视为确认，只能调 confirm_order"；工具侧再兜底：`draft_id` 缺失/传错时退回最近一版草稿 |
| 蓝牙耳机（带电普货）被模型拿政策挡在门外 | 提示词明确"禁运/超量/目的国不支持这些硬判断都交给工具，不要自己劝退" |
| 「改收货地址」模型先追问订单号，没建工单 | 改为直接 `escalate_to_human`，订单号未知就写进摘要 |
| 纯模型措辞漂移，原关键词断言大面积失败 | 断言放宽：关键词支持 `\|A\|B` 的 OR，工具支持 `a\|b` 任一 / `!tool` 禁止；数据库断言仍是硬指标 |
| 「巴西/超 200 件/锂电池」模型照样调 `create_order` | 这本来就是设计：工具返回结构化拒绝（`unsupported_country` / `over_limit` / `banned`），断言改为"调用工具但数据库零增量" |

---

## 九、真实大模型（唯一思考路径）

## 九、真实大模型（唯一思考路径）

项目**没有离线规则模式**，所有对话都由真实模型完成（配置文件 `back/src/main/resources/application.yml`）：

```yaml
app:
  llm:
    base-url: https://api.deepseek.com/v1
    model: deepseek-chat
    api-key: ${LLM_API_KEY:sk-...}      # 环境变量优先，未设置则用文件里的本地 key
```

> 演示项目的 key 只写在本机这个 yml 里，没有进 README、没有进任何提交物；换成自己的 key 时改这一行或设置环境变量 `LLM_API_KEY` 即可。

接口只剩一个只读端点：

| 接口 | 说明 |
|---|---|
| `GET /api/agent/mode` | 返回 `{mode, configured, provider, model}`，`mode` 只可能是 `llm` 或 `unconfigured` |
| `GET /api/health` | 额外带 `agentMode` / `llmConfigured` / `llmModel`，前端据此显示当前模型 |

模型自己决定调哪个工具、要不要多轮（最多 4 轮工具循环），系统提示写的是"纪律清单"：不许编订单号/时效/金额、政策类必须先 `search_policy`、下单 9 项没收齐不许建单、食品接触类先检索再 `confirm_order`、批量操作必须有范围、批量取消必须带原状态。模型异常不会装作成功：回复里明确"这一轮没有执行任何写库操作"。

**代价与取舍**：断网/欠费/限流时演示不可用（这是有意的——不再提供"看起来能用其实是规则"的假路径）；测试断言因此放宽为"关键词 OR + 数据库断言为主"。

---

## 十、已知限制（主动说清楚，比藏起来好）

1. **完全依赖真实模型**：断网、欠费、限流都会直接影响演示；没有离线兜底，这是刻意的取舍（宁可明确报错，也不给假成功）。
2. 语义召回的质量目前默认由离线哈希向量提供（无真语义），接入真 embedding 后才会体现"近义表达"优势；Cross-encoder 重排仍未实现，融合止于 RRF。
3. SQLite 单机、Hikari 连接池只开了 4 个连接，为演示够用，不是生产方案。
4. 无鉴权，用户身份写死在配置（`app.current-user`），真实项目需要接 SSO/租户隔离。
5. `cancel_order` 的"退款"只是文案，没有对接支付链路。
6. 模型回答的措辞每轮会有差异，测试断言因此只卡"工具调用 + 数据库结果 + 少量关键词"。
7. 下单草稿（`pendingOrders`）只挂在进程内存里，服务重启就丢；生产要落 Redis。
8. 合规闸门只对"食品接触类"（水杯/陶瓷杯/餐具）生效，其他品类的目的国限制仍靠政策问答 + 人工判断。
9. API Key 明文存在本机 `application.yml`，仅适合本机演示；真实项目应走密钥管理（KMS/环境注入）并加调用配额。
