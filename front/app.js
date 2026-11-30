const API = "";
const SESSION_KEY = "logistics-admin-session";
const sessionId = localStorage.getItem(SESSION_KEY) || ("admin-" + Math.random().toString(36).slice(2, 10));
localStorage.setItem(SESSION_KEY, sessionId);

const esc = t => String(t == null ? "" : t)
  .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");

/* ------------------------------------------------------- tabs */
document.querySelectorAll(".nav-item").forEach(btn => {
  btn.onclick = () => {
    document.querySelectorAll(".nav-item").forEach(b => b.classList.remove("active"));
    document.querySelectorAll(".pane").forEach(p => p.classList.remove("active"));
    btn.classList.add("active");
    const pane = document.getElementById("pane-" + btn.dataset.tab);
    if (pane) pane.classList.add("active");
    if (btn.dataset.tab === "logs") loadLogs();
    if (btn.dataset.tab === "tests") loadTests();
    if (btn.dataset.tab === "policies") loadPolicies();
    if (btn.dataset.tab === "rag") loadRagStatus();
  };
});

/* ------------------------------------------------------- overview */
async function loadOverview() {
  try {
    const [stats, db, health] = await Promise.all([
      fetch(API + "/api/admin/stats").then(r => r.json()),
      fetch(API + "/api/admin/db/stats").then(r => r.json()),
      fetch(API + "/api/health").then(r => r.json())
    ]);
    document.getElementById("statCards").innerHTML = [
      ["订单总数", stats.total],
      ["待处理工单", stats.tickets],
      ["政策文档", health.policies],
      ["RAG 片段", health.chunks]
    ].map(([label, num]) =>
      '<div class="card"><div class="num">' + esc(num) + '</div><div class="label">' + label + "</div></div>"
    ).join("");

    document.getElementById("byStatus").innerHTML =
      Object.entries(stats.byStatus || {}).map(([k, v]) =>
        "<li>" + esc(k) + "<span>" + esc(v) + " 单</span></li>").join("");

    document.getElementById("byCountry").innerHTML =
      Object.entries(stats.byCountry || {}).map(([k, v]) =>
        "<li>" + esc(k) + "<span>" + esc(v) + " 单</span></li>").join("");

    document.getElementById("dbRows").innerHTML =
      '<li>合计<span>' + esc(db.totalRows) + " 行</span></li>" +
      Object.entries(db.tables || {}).map(([k, v]) =>
        "<li>" + esc(k) + "<span>" + esc(v) + "</span></li>").join("");

    document.getElementById("sysStatus").textContent =
      "MCP " + (health.mcp && health.mcp.ready ? "已连接" : "待调用") + " · 用户 " + health.user +
      " · " + (health.llmModel || "大模型") +
      " · RAG " + (health.ragMode || "-") + "/" + (health.embeddingSemantic ? "真语义" : "哈希");
  } catch (e) {
    document.getElementById("sysStatus").textContent = "服务未就绪";
  }
}

/* ------------------------------------------------------- orders */
async function loadOrders() {
  const params = new URLSearchParams();
  const map = {
    customer: "fCustomer", country: "fCountry", region: "fRegion",
    status: "fStatus", orderNo: "fOrderNo"
  };
  Object.entries(map).forEach(([k, id]) => {
    const v = document.getElementById(id).value.trim();
    if (v) params.set(k, v);
  });
  params.set("limit", "50");
  const data = await fetch(API + "/api/admin/orders?" + params.toString()).then(r => r.json());
  const tbody = document.querySelector("#orderTable tbody");
  tbody.innerHTML = (data.items || []).map(o =>
    "<tr><td>" + esc(o.order_no) + "</td><td>" + esc(o.customer_name) + "</td><td>" +
    esc(o.country) + " " + esc(o.city) + "</td><td>" + esc(o.goods_name) + "</td><td>" +
    esc(o.quantity) + '</td><td><span class="tag">' + esc(o.ship_status) + "</span></td><td>" +
    esc(o.logistics_no || "-") + "</td><td>" + esc(o.created_at) + "</td></tr>"
  ).join("");
  document.getElementById("orderSummary").textContent =
    "共 " + data.total + " 单（条件：" + data.filter + "），最多展示 50 条";
}

/* ------------------------------------------------------- policies */
async function loadPolicies() {
  const data = await fetch(API + "/api/admin/policies").then(r => r.json());
  document.getElementById("chunkInfo").textContent = "RAG 片段 " + data.chunks;
  const list = document.getElementById("policyList");
  list.innerHTML = (data.items || []).map(p =>
    '<div class="policy-item" data-key="' + esc(p.doc_key) + '">' +
    '<div class="k">' + esc(p.doc_key) + "</div>" +
    '<div class="t">' + esc(p.title) + "</div>" +
    '<div class="v">v' + esc(p.version) + " · " + esc(p.len) + " 字 · " + esc(p.updated_by || "") + "</div></div>"
  ).join("");
  list.querySelectorAll(".policy-item").forEach(item => {
    item.onclick = async () => {
      const doc = await fetch(API + "/api/admin/policies/" + item.dataset.key).then(r => r.json());
      document.getElementById("pDocKey").value = doc.doc_key;
      document.getElementById("pTitle").value = doc.title;
      document.getElementById("pContent").value = doc.content;
      document.getElementById("saveHint").textContent = "当前 v" + doc.version;
    };
  });
}

document.getElementById("savePolicy").onclick = async () => {
  const body = {
    docKey: document.getElementById("pDocKey").value.trim(),
    title: document.getElementById("pTitle").value.trim(),
    content: document.getElementById("pContent").value
  };
  if (!body.title || body.content.length < 20) {
    document.getElementById("saveHint").textContent = "标题必填，正文至少 20 字";
    return;
  }
  const res = await fetch(API + "/api/admin/policies", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body)
  });
  if (!res.ok) {
    document.getElementById("saveHint").textContent = "保存失败：" + res.status;
    return;
  }
  const doc = await res.json();
  document.getElementById("saveHint").textContent = "已保存 v" + doc.version + "，片段合计 " + doc.chunks;
  loadPolicies();
};

/* ------------------------------------------------------- admin agent */
const adminMessages = document.getElementById("adminMessages");
const adminInput = document.getElementById("adminInput");

function pushMsg(role, text, steps, meta) {
  const wrap = document.createElement("div");
  wrap.className = "msg " + (role === "user" ? "user" : "bot");
  const bubble = document.createElement("div");
  bubble.className = "bubble";
  bubble.innerHTML = "<span>" + esc(text).replace(/\n/g, "<br>") + "</span>";
  if (steps && steps.length) {
    const d = document.createElement("details");
    d.className = "trace";
    d.innerHTML = "<summary>工具调用链（" + steps.length + " 步）</summary>";
    const pre = document.createElement("pre");
    pre.textContent = JSON.stringify(steps.map(s => ({ tool: s.tool, args: s.args, ok: s.ok, ms: s.ms, data: s.data, error: s.error })), null, 2);
    d.appendChild(pre);
    bubble.appendChild(d);
  }
  if (meta) {
    const m = document.createElement("div");
    m.className = "meta";
    m.textContent = meta;
    bubble.appendChild(m);
  }
  wrap.appendChild(bubble);
  adminMessages.appendChild(wrap);
  adminMessages.scrollTop = adminMessages.scrollHeight;
}

async function adminSend(text) {
  const message = (text || adminInput.value || "").trim();
  if (!message) return;
  pushMsg("user", message);
  adminInput.value = "";
  const btn = document.querySelector("#adminForm button");
  btn.disabled = true;
  try {
    const data = await fetch(API + "/api/admin/chat", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ sessionId, message })
    }).then(r => r.json());
    pushMsg("bot", data.reply, data.steps, data.intent + " · " + data.latencyMs + "ms");
    loadOverview();
    if (data.mutated) { loadOrders(); loadPolicies(); loadLogs(); }
  } catch (e) {
    pushMsg("bot", "执行失败：" + e.message);
  } finally {
    btn.disabled = false;
  }
}

const ADMIN_SUGGESTIONS = [
  "把张三所有发到欧洲的货全部停了",
  "把发往美国的待发货订单标记为已发货",
  "查询所有物流暂停的订单",
  "统计各国家的订单数量",
  "把陈晓发往英国的订单暂停"
];
const sbox = document.getElementById("adminSuggest");
ADMIN_SUGGESTIONS.forEach(s => {
  const chip = document.createElement("span");
  chip.className = "chip";
  chip.textContent = s;
  chip.onclick = () => { adminInput.value = s; adminSend(); };
  sbox.appendChild(chip);
});

document.getElementById("adminForm").onsubmit = e => { e.preventDefault(); adminSend(); };

/* ------------------------------------------------------- rag compare */
function ragItem(title, docKey, metric, passed, excerpt) {
  return '<li class="' + (passed ? "" : "dim") + '">' +
    '<div class="t">' + esc(title || docKey) + "</div>" +
    '<div class="k">' + esc(docKey) + " · " + esc(metric) + "</div>" +
    '<div class="x">' + esc(excerpt) + "</div></li>";
}

async function loadRagStatus() {
  try {
    const st = await fetch(API + "/api/rag/status").then(r => r.json());
    document.getElementById("ragInfo").textContent =
      "mode=" + st.mode + " · rrf_k=" + st.rrf_k + " · BM25 片段 " + st.bm25_chunks + " / 向量 " + st.vector.chunks;
    const emb = st.embedding || {};
    document.getElementById("ragEmbed").innerHTML =
      "<li>提供方<span>" + esc(emb.provider) + "</span></li>" +
      "<li>模型<span>" + esc(emb.model) + "</span></li>" +
      "<li>维度<span>" + esc(emb.dim) + "</span></li>" +
      "<li>语义能力<span>" + (emb.semantic ? "真 embedding" : "哈希特征（无真实语义）") + "</span></li>" +
      "<li>缓存<span>" + esc(emb.cached) + " 条</span></li>" +
      (emb.error ? "<li>最近错误<span>" + esc(emb.error) + "</span></li>" : "");
  } catch (e) { /* 忽略 */ }
}

async function ragCompare() {
  const q = document.getElementById("ragQuery").value.trim();
  if (!q) return;
  const data = await fetch(API + "/api/rag/compare?query=" + encodeURIComponent(q)).then(r => r.json());
  document.getElementById("ragBm25Gate").textContent = "门槛：" + data.bm25_gate;
  document.getElementById("ragVecGate").textContent = "门槛：" + data.vector_gate;
  document.getElementById("ragHybGate").textContent = "RRF k=60，合并两路名次";
  document.getElementById("ragBm25").innerHTML = (data.bm25_top5 || []).map(h =>
    ragItem(h.title, h.doc_key, "score " + h.score + " · coverage " + h.coverage, h.pass_gate, h.excerpt)).join("")
    || '<li class="dim">无命中</li>';
  document.getElementById("ragVec").innerHTML = (data.vector_top5 || []).map(h =>
    ragItem(h.title, h.doc_key, "cosine " + h.similarity, h.pass_gate, h.excerpt)).join("")
    || '<li class="dim">无命中</li>';
  document.getElementById("ragHyb").innerHTML = (data.hybrid_top5 || []).map(h =>
    ragItem(h.title, h.doc_key, "rrf " + h.rrf_score, true, h.excerpt)).join("")
    || '<li class="dim">融合后为空 → 模型必须回答"没有检索到"，不许编</li>';
  loadRagStatus();
}

document.getElementById("ragBtn").onclick = ragCompare;
document.getElementById("ragQuery").onkeydown = e => { if (e.key === "Enter") ragCompare(); };

/* ------------------------------------------------------- logs */
async function loadLogs() {
  const data = await fetch(API + "/api/admin/logs?limit=40").then(r => r.json());
  document.querySelector("#logTable tbody").innerHTML = (data.items || []).map(l =>
    "<tr><td>" + esc(l.created_at) + "</td><td>" + esc(l.actor) + '</td><td class="wrap">' + esc(l.user_message) +
    "</td><td>" + esc(l.intent) + "</td><td>" + esc(l.tools) + "</td><td>" + esc(l.latency_ms) + "ms</td><td>" +
    (l.ok === 1 ? '<span class="tag ok">成功</span>' : '<span class="tag bad">失败</span>') + "</td></tr>"
  ).join("");
}

/* ------------------------------------------------------- tests */
async function loadTests() {
  const data = await fetch(API + "/api/test/cases").then(r => r.json());
  const pass = data.filter(t => t.last_pass === 1).length;
  const fail = data.filter(t => t.last_pass === 0).length;
  document.getElementById("testInfo").textContent =
    "共 " + data.length + " 条 · 通过 " + pass + " · 失败 " + fail;
  document.querySelector("#testTable tbody").innerHTML = data.map(t =>
    "<tr><td>" + t.id + "</td><td>" + esc(t.scene) + '</td><td class="wrap">' + esc(t.input_text) +
    "</td><td>" + esc(t.expect_tool || "（不调用工具）") + "</td><td>" +
    (t.last_pass === 1 ? '<span class="tag ok">通过</span>' :
      t.last_pass === 0 ? '<span class="tag bad">失败</span>' : '<span class="tag">未运行</span>') +
    '</td><td class="wrap">' + esc((t.last_reply || "").slice(0, 90)) + "</td></tr>"
  ).join("");
}

/* ------------------------------------------------------- reset */
document.getElementById("resetBtn").onclick = async () => {
  if (!confirm("将把数据库恢复到种子状态（测试新增的订单与改动会丢失），继续？")) return;
  const res = await fetch(API + "/api/test/reset", { method: "POST" });
  const data = await res.json();
  document.getElementById("sysStatus").textContent = "已重置 · 订单 " + data.orders + " 条";
  loadOverview(); loadOrders(); loadPolicies(); loadTests();
};

/* ------------------------------------------------------- init */
async function initFilters() {
  const cfg = await fetch(API + "/api/config").then(r => r.json());
  const fill = (id, list, placeholder) => {
    const el = document.getElementById(id);
    list.forEach(v => {
      const opt = document.createElement("option");
      opt.value = v; opt.textContent = v;
      el.appendChild(opt);
    });
  };
  fill("fCountry", cfg.countries);
  fill("fRegion", cfg.regions);
  fill("fStatus", cfg.statuses);
}

document.getElementById("searchBtn").onclick = loadOrders;
initFilters();
loadOverview();
loadOrders();
loadPolicies();
