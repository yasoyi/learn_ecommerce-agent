const API = "";
const SESSION_KEY = "logistics-user-session";
const sessionId = localStorage.getItem(SESSION_KEY) || ("user-" + Math.random().toString(36).slice(2, 10));
localStorage.setItem(SESSION_KEY, sessionId);

const messagesEl = document.getElementById("messages");
const ordersEl = document.getElementById("orders");
const orderCountEl = document.getElementById("orderCount");
const inputEl = document.getElementById("input");
const formEl = document.getElementById("chatForm");
const statusEl = document.getElementById("sysStatus");
const userEl = document.getElementById("userName");

const SUGGESTIONS = [
  "帮我寄 2 个手机壳到德国柏林，收件人 欧德阳，电话 13800001111，地址 Hauptstr 12，取货地址 深圳宝安仓，取货时间 2026-12-02 上午",
  "我要寄 100 个水杯到德国汉堡XX仓库",
  "查一下我的订单",
  "CBX20261130011 到哪了",
  "欧洲清关需要准备什么资料",
  "充电宝能寄到德国吗",
];

/* ---------------------------------------------------- 基础 UI */

function esc(text) {
  return String(text == null ? "" : text)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
}

function addMessage(role, text, steps, meta) {
  const wrap = document.createElement("div");
  wrap.className = "msg " + (role === "user" ? "user" : "bot");
  const bubble = document.createElement("div");
  bubble.className = "bubble";
  bubble.innerHTML = "<p>" + esc(text).replace(/\n/g, "</p><p>") + "</p>";

  if (steps && steps.length) {
    const detail = document.createElement("details");
    detail.className = "trace";
    detail.innerHTML = "<summary>查看工具调用链（" + steps.length + " 步）</summary>";
    const pre = document.createElement("pre");
    pre.textContent = JSON.stringify(steps.map(s => ({
      tool: s.tool, ok: s.ok, args: s.args, ms: s.ms, data: s.data, error: s.error
    })), null, 2);
    detail.appendChild(pre);
    bubble.appendChild(detail);
  }
  if (meta) {
    const m = document.createElement("div");
    m.className = "meta";
    m.textContent = meta;
    bubble.appendChild(m);
  }
  wrap.appendChild(bubble);
  messagesEl.appendChild(wrap);
  messagesEl.scrollTop = messagesEl.scrollHeight;
}

function renderSuggestions() {
  const box = document.getElementById("suggest");
  SUGGESTIONS.forEach(s => {
    const chip = document.createElement("span");
    chip.className = "chip";
    chip.textContent = s;
    chip.onclick = () => { inputEl.value = s; formEl.requestSubmit(); };
    box.appendChild(chip);
  });
}

async function send(text) {
  const message = (text || inputEl.value || "").trim();
  if (!message) return;
  addMessage("user", message);
  inputEl.value = "";
  const btn = formEl.querySelector("button");
  btn.disabled = true;
  try {
    const res = await fetch(API + "/api/chat", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ sessionId, message })
    });
    const data = await res.json();
    addMessage("bot", data.reply, data.steps, "意图 " + data.intent + " · " + data.latencyMs + "ms");
    // 只要这一轮动过库（下单/取消/转人工），立刻刷新订单表，避免"刚创建却没同步"
    if (data.mutated || /已创建订单|已取消/.test(data.reply || "")) loadOrders();
  } catch (e) {
    addMessage("bot", "网络或服务异常：" + e.message);
  } finally {
    btn.disabled = false;
    inputEl.focus();
  }
}

/* ---------------------------------------------------- 订单 */

async function loadOrders() {
  try {
    const res = await fetch(API + "/api/my/orders?limit=50");
    const data = await res.json();
    orderCountEl.textContent = "共 " + data.total + " 单";
    ordersEl.innerHTML = "";
    (data.items || []).forEach(o => {
      const div = document.createElement("div");
      div.className = "order";
      div.innerHTML =
        '<div class="order-top"><span class="no">' + esc(o.order_no) + "</span>" +
        '<span class="status-chip s-' + esc(o.ship_status) + '">' + esc(o.ship_status) + "</span></div>" +
        '<div class="order-body">' + esc(o.goods_name) + " ×" + esc(o.quantity) + " → " +
        esc(o.country) + " " + esc(o.city) + "</div>";
      div.onclick = () => send("订单 " + o.order_no + " 现在到哪了");
      ordersEl.appendChild(div);
    });
  } catch (e) {
    orderCountEl.textContent = "加载失败";
  }
}

async function loadProfile() {
  try {
    const [p, h] = await Promise.all([
      fetch(API + "/api/my/profile").then(r => r.json()),
      fetch(API + "/api/health").then(r => r.json())
    ]);
    userEl.textContent = p.name;
    statusEl.textContent = "MCP " + (h.mcp && h.mcp.ready ? "已连接" : "待调用") +
      " · 知识库 " + h.policies + " 篇 / " + h.chunks + " 片段 · " + (h.llmModel || "大模型");
  } catch (e) {
    statusEl.textContent = "服务未就绪";
  }
}

formEl.addEventListener("submit", e => { e.preventDefault(); send(); });
renderSuggestions();
loadOrders();
loadProfile();
