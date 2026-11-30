package com.demo.logistics.db;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class Repo {

    public static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate jdbc;

    public Repo(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ 订单

    public List<Map<String, Object>> findOrders(OrdersFilter f, int limit) {
        String sql = "select * from orders" + f.whereClause() + " order by id desc limit " + Math.max(1, limit);
        return jdbc.queryForList(sql, f.args().toArray());
    }

    public long countOrders(OrdersFilter f) {
        Long n = jdbc.queryForObject("select count(*) from orders" + f.whereClause(), Long.class, f.args().toArray());
        return n == null ? 0 : n;
    }

    public Map<String, Object> order(String orderNo) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select * from orders where order_no = ?", orderNo);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<Map<String, Object>> tracks(String orderNo) {
        return jdbc.queryForList(
                "select seq,node_time,location,description from order_tracks where order_no = ? order by seq",
                orderNo);
    }

    public String createOrder(Map<String, Object> d) {
        long n = countOrders(OrdersFilter.of());
        for (int i = 0; i < 200; i++) {
            String no = "CBX20261130" + String.format("%03d", n + 1 + i);
            if (order(no) == null) {
                jdbc.update("insert into orders(order_no,customer_name,customer_phone,country,region,city,address,"
                                + "goods_name,category,quantity,amount,currency,ship_status,created_at,remark,created_by,"
                                + "receiver,pickup_address,pickup_time,material) "
                                + "values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        no, d.get("customer_name"), d.getOrDefault("customer_phone", ""),
                        d.get("country"), d.get("region"), d.get("city"), d.getOrDefault("address", ""),
                        d.get("goods_name"), d.getOrDefault("category", "普货"),
                        ((Number) d.getOrDefault("quantity", 1)).intValue(),
                        ((Number) d.getOrDefault("amount", 0)).doubleValue(),
                        d.getOrDefault("currency", "USD"), "待发货",
                        LocalDateTime.now().format(FMT), d.getOrDefault("remark", ""), d.getOrDefault("created_by", "agent"),
                        d.getOrDefault("receiver", ""), d.getOrDefault("pickup_address", ""),
                        d.getOrDefault("pickup_time", ""), d.getOrDefault("material", ""));
                addTrack(no, "订单已创建，等待仓库出库", "系统");
                return no;
            }
        }
        throw new IllegalStateException("订单号生成失败");
    }

    public boolean cancelOrder(String orderNo) {
        int updated = jdbc.update("update orders set ship_status = '已取消' where order_no = ? and ship_status = '待发货'", orderNo);
        if (updated > 0) addTrack(orderNo, "订单已取消，客户主动撤单", "系统");
        return updated > 0;
    }

    public int updateStatus(String orderNo, String status) {
        return jdbc.update("update orders set ship_status = ? where order_no = ?", status, orderNo);
    }

    /** 批量改状态，返回被修改的订单号列表（最多 200 单）。 */
    public List<String> batchUpdate(OrdersFilter f, String status) {
        List<Map<String, Object>> rows = findOrders(f, 200);
        List<String> changed = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String no = String.valueOf(row.get("order_no"));
            if (status.equals(String.valueOf(row.get("ship_status")))) continue;
            jdbc.update("update orders set ship_status = ? where order_no = ?", status, no);
            addTrack(no, "运营批量操作：状态变更为「" + status + "」", "admin-agent");
            changed.add(no);
        }
        return changed;
    }

    public Map<String, Long> statusStats() {
        Map<String, Long> m = new LinkedHashMap<>();
        jdbc.queryForList("select ship_status s, count(*) c from orders group by ship_status")
                .forEach(r -> m.put(String.valueOf(r.get("s")), ((Number) r.get("c")).longValue()));
        return m;
    }

    public Map<String, Long> countryStats() {
        Map<String, Long> m = new LinkedHashMap<>();
        jdbc.queryForList("select country s, count(*) c from orders group by country order by c desc")
                .forEach(r -> m.put(String.valueOf(r.get("s")), ((Number) r.get("c")).longValue()));
        return m;
    }

    public void addTrack(String orderNo, String description, String location) {
        Integer max = jdbc.queryForObject(
                "select coalesce(max(seq),0) from order_tracks where order_no = ?", Integer.class, orderNo);
        int seq = max == null ? 1 : max + 1;
        jdbc.update("insert into order_tracks(order_no,seq,node_time,location,description) values(?,?,?,?,?)",
                orderNo, seq, LocalDateTime.now().format(FMT), location, description);
    }

    // ------------------------------------------------------------------ 政策

    public List<Map<String, Object>> policies() {
        return jdbc.queryForList("select doc_key,title,version,updated_at,updated_by,length(content) len from policies order by doc_key");
    }

    public List<Map<String, Object>> policiesWithContent() {
        return jdbc.queryForList("select doc_key,title,version,content from policies order by doc_key");
    }

    public Map<String, Object> policy(String docKey) {        List<Map<String, Object>> rows = jdbc.queryForList(
                "select doc_key,title,version,content,updated_at,updated_by from policies where doc_key = ?", docKey);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Map<String, Object> policyByTitleLike(String kw) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select doc_key,title,version,content from policies where title like ? or doc_key like ?",
                "%" + kw + "%", "%" + kw + "%");
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void replacePolicy(String docKey, String title, String content, String actor) {
        Map<String, Object> old = policy(docKey);
        int version = old == null ? 1 : ((Number) old.get("version")).intValue() + 1;
        jdbc.update("insert into policies(doc_key,title,version,content,updated_at,updated_by) values(?,?,?,?,?,?) "
                        + "on conflict(doc_key) do update set title=excluded.title, version=excluded.version, "
                        + "content=excluded.content, updated_at=excluded.updated_at, updated_by=excluded.updated_by",
                docKey, title, version, content, LocalDateTime.now().format(FMT), actor);
    }

    public void saveChunks(String docKey, List<String> chunks) {
        jdbc.update("delete from policy_chunks where doc_key = ?", docKey);
        int i = 0;
        for (String c : chunks) {
            jdbc.update("insert into policy_chunks(doc_key,chunk_no,content) values(?,?,?)", docKey, i++, c);
        }
    }

    public List<Map<String, Object>> chunks() {
        return jdbc.queryForList("select doc_key,chunk_no,content from policy_chunks");
    }

    // ------------------------------------------------------------------ 向量缓存（落库，重启免重算）

    /** 读取某模型下已落库的全部向量：text_hash → float[]。dim 与字节数不一致的脏行直接丢弃。 */
    public Map<String, float[]> loadVectors(String model) {
        Map<String, float[]> out = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "select text_hash,dim,vec from policy_vectors where model = ?", model)) {
            Object raw = row.get("vec");
            if (!(raw instanceof byte[] bytes) || bytes.length == 0 || bytes.length % 4 != 0) continue;
            int dim = row.get("dim") == null ? 0 : ((Number) row.get("dim")).intValue();
            if (dim != bytes.length / 4) continue;
            out.put(String.valueOf(row.get("text_hash")), toFloats(bytes));
        }
        return out;
    }

    public void saveVector(String textHash, String model, String docKey, int chunkNo, float[] vec) {
        jdbc.update("insert into policy_vectors(text_hash,model,doc_key,chunk_no,dim,vec,updated_at) "
                        + "values(?,?,?,?,?,?,?) "
                        + "on conflict(text_hash,model) do update set doc_key=excluded.doc_key, "
                        + "chunk_no=excluded.chunk_no, dim=excluded.dim, vec=excluded.vec, updated_at=excluded.updated_at",
                textHash, model, docKey, chunkNo, vec.length, toBytes(vec),
                LocalDateTime.now().format(FMT));
    }

    /** 政策改过之后，同一模型下已经没人引用的老向量删掉，避免表无限膨胀。 */
    public int pruneVectors(String model, java.util.Set<String> keepHashes) {
        if (keepHashes.isEmpty()) {
            return jdbc.update("delete from policy_vectors where model = ?", model);
        }
        StringBuilder sql = new StringBuilder("delete from policy_vectors where model = ? and text_hash not in (");
        Object[] args = new Object[keepHashes.size() + 1];
        args[0] = model;
        int i = 1;
        for (String h : keepHashes) {
            sql.append(i > 1 ? ",?" : "?");
            args[i++] = h;
        }
        sql.append(")");
        return jdbc.update(sql.toString(), args);
    }

    public long vectorCount() {
        Long n = jdbc.queryForObject("select count(*) from policy_vectors", Long.class);
        return n == null ? 0 : n;
    }

    private static byte[] toBytes(float[] v) {
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(v.length * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (float f : v) buf.putFloat(f);
        return buf.array();
    }

    private static float[] toFloats(byte[] bytes) {
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        float[] v = new float[bytes.length / 4];
        for (int i = 0; i < v.length; i++) v[i] = buf.getFloat();
        return v;
    }

    // ------------------------------------------------------------------ 工单 / 日志

    public long addTicket(String customer, String reason, String source) {
        jdbc.update("insert into tickets(customer_name,reason,status,created_at,source) values(?,?,?,?,?)",
                customer, reason, "待处理", LocalDateTime.now().format(FMT), source);
        Long n = jdbc.queryForObject("select max(id) from tickets", Long.class);
        return n == null ? 0 : n;
    }

    public List<Map<String, Object>> tickets() {
        return jdbc.queryForList("select * from tickets order by id desc limit 50");
    }

    public long ticketCount() {
        Long n = jdbc.queryForObject("select count(*) from tickets", Long.class);
        return n == null ? 0 : n;
    }

    public void insertLog(String sessionId, String actor, String message, String intent,
                          String tools, String reply, boolean ok, long latency) {
        jdbc.update("insert into agent_logs(session_id,actor,user_message,intent,tools,reply,ok,latency_ms,created_at) "
                        + "values(?,?,?,?,?,?,?,?,?)",
                sessionId, actor, message, intent, tools, reply, ok ? 1 : 0, latency,
                LocalDateTime.now().format(FMT));
    }

    public List<Map<String, Object>> logs(int limit) {
        return jdbc.queryForList("select * from agent_logs order by id desc limit " + Math.max(1, limit));
    }

    // ------------------------------------------------------------------ 测试样本

    public List<Map<String, Object>> samples() {
        return jdbc.queryForList("select * from nl_test_samples order by id");
    }

    public void updateSampleResult(long id, boolean pass, String reply) {
        jdbc.update("update nl_test_samples set last_pass=?, last_reply=?, last_run=? where id=?",
                pass ? 1 : 0, truncate(reply, 400), LocalDateTime.now().format(FMT), id);
    }

    private String truncate(String s, int n) {
        if (s == null) return null;
        return s.length() <= n ? s : s.substring(0, n);
    }

    public Map<String, Long> tableCounts() {
        Map<String, Long> m = new LinkedHashMap<>();
        for (String t : List.of("users", "orders", "order_tracks", "policies", "policy_chunks", "policy_vectors",
                "tickets", "agent_logs", "nl_test_samples")) {
            Long n = jdbc.queryForObject("select count(*) from " + t, Long.class);
            m.put(t, n == null ? 0 : n);
        }
        return m;
    }
}
