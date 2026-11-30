CREATE TABLE IF NOT EXISTS users (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT UNIQUE NOT NULL,
  phone TEXT,
  region TEXT,
  role TEXT DEFAULT 'customer'
);

CREATE TABLE IF NOT EXISTS orders (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  order_no TEXT UNIQUE NOT NULL,
  customer_name TEXT NOT NULL,
  customer_phone TEXT,
  country TEXT NOT NULL,
  region TEXT NOT NULL,
  city TEXT NOT NULL,
  address TEXT,
  goods_name TEXT NOT NULL,
  category TEXT NOT NULL,
  quantity INTEGER NOT NULL,
  amount REAL NOT NULL,
  currency TEXT DEFAULT 'USD',
  ship_status TEXT NOT NULL,
  logistics_no TEXT,
  carrier TEXT,
  created_at TEXT NOT NULL,
  shipped_at TEXT,
  eta TEXT,
  remark TEXT,
  created_by TEXT DEFAULT 'seed',
  receiver TEXT,
  pickup_address TEXT,
  pickup_time TEXT,
  material TEXT
);
CREATE INDEX IF NOT EXISTS idx_orders_customer ON orders(customer_name);
CREATE INDEX IF NOT EXISTS idx_orders_status ON orders(ship_status);
CREATE INDEX IF NOT EXISTS idx_orders_country ON orders(country);

CREATE TABLE IF NOT EXISTS order_tracks (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  order_no TEXT NOT NULL,
  seq INTEGER NOT NULL,
  node_time TEXT,
  location TEXT,
  description TEXT
);
CREATE INDEX IF NOT EXISTS idx_tracks_order ON order_tracks(order_no, seq);

CREATE TABLE IF NOT EXISTS policies (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  doc_key TEXT UNIQUE NOT NULL,
  title TEXT NOT NULL,
  version INTEGER DEFAULT 1,
  content TEXT NOT NULL,
  updated_at TEXT,
  updated_by TEXT
);

CREATE TABLE IF NOT EXISTS policy_chunks (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  doc_key TEXT NOT NULL,
  chunk_no INTEGER NOT NULL,
  content TEXT NOT NULL
);

-- 向量落库：按「模型 + 片段文本哈希」缓存，文本没变就不重复调用 embedding 服务。
-- 换模型（hash-512 → text-embedding-v3）会自然 miss，不会把两套向量空间混在一起。
CREATE TABLE IF NOT EXISTS policy_vectors (
  text_hash TEXT NOT NULL,
  model TEXT NOT NULL,
  doc_key TEXT NOT NULL,
  chunk_no INTEGER NOT NULL,
  dim INTEGER NOT NULL,
  vec BLOB NOT NULL,
  updated_at TEXT,
  PRIMARY KEY (text_hash, model)
);

CREATE TABLE IF NOT EXISTS tickets (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  customer_name TEXT,
  reason TEXT,
  status TEXT DEFAULT '待处理',
  created_at TEXT,
  source TEXT
);

CREATE TABLE IF NOT EXISTS agent_logs (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  session_id TEXT,
  actor TEXT,
  user_message TEXT,
  intent TEXT,
  tools TEXT,
  reply TEXT,
  ok INTEGER,
  latency_ms INTEGER,
  created_at TEXT
);

CREATE TABLE IF NOT EXISTS nl_test_samples (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  scene TEXT,
  category TEXT,
  input_text TEXT,
  expect_tool TEXT,
  expect_keywords TEXT,
  db_check TEXT,
  note TEXT,
  last_pass INTEGER,
  last_reply TEXT,
  last_run TEXT
);
