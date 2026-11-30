package com.demo.logistics.rag;

import com.demo.logistics.config.AppProperties;
import com.demo.logistics.db.Repo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 向量索引（暴力精确检索 + SQLite 落库缓存）。
 *
 * 两层：
 *  1. 检索：16 个片段逐个算余弦（向量已 L2 归一化，点积即余弦），**精确**、无 ANN 召回损失；
 *  2. 缓存：向量按「模型 + 片段文本哈希」落到 policy_vectors，重启不重新调用 embedding 服务，
 *     断网也能用上次算好的真语义向量。
 *
 * 为什么用文本哈希而不是 doc_key + chunk_no 做缓存键：
 *   政策改一个字就会整体重切，chunk_no 全错位；文本哈希只让**真正变过的片段**失效。
 */
@Component
public class VectorIndex {

    private static final Logger log = LoggerFactory.getLogger(VectorIndex.class);

    public record Hit(String docKey, String title, int version, String chunk, double similarity) {}

    private static class Entry {
        String docKey;
        String title;
        int version;
        String text;
        String textHash;
        int chunkNo;
        float[] vec;
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Repo repo;
    private final AppProperties props;

    private volatile boolean ready;
    private volatile String lastError;
    private volatile boolean degraded;      // 远程 embedding 失败、退化成哈希
    private volatile String model = "";
    private volatile int loadedFromDb;      // 本次重建从库里命中几条
    private volatile int computed;          // 本次重建真正调用了 embedding 几条
    private volatile long dbRows;

    public VectorIndex(Repo repo, AppProperties props) {
        this.repo = repo;
        this.props = props;
    }

    public int size() { return entries.size(); }
    public boolean ready() { return ready; }
    public String lastError() { return lastError; }

    /**
     * 重建向量索引：切块复用 PolicyIndex.chunksOf()，保证两路召回的片段边界完全一致
     * （否则两路结果没法用「片段」这个粒度做 RRF 融合）。
     */
    public synchronized void rebuild(List<Map<String, Object>> policies, PolicyIndex index, EmbeddingClient embedder) {
        entries.clear();
        ready = false;
        lastError = null;
        degraded = false;
        loadedFromDb = 0;
        computed = 0;
        model = embedder.model();
        try {
            List<Entry> tmp = new ArrayList<>();
            for (Map<String, Object> p : policies) {
                String key = String.valueOf(p.get("doc_key"));
                String title = String.valueOf(p.get("title"));
                int version = p.get("version") == null ? 1 : ((Number) p.get("version")).intValue();
                int chunkNo = 0;
                for (Map<String, Object> c : index.chunksOf(key)) {
                    Entry e = new Entry();
                    e.docKey = key;
                    e.title = title;
                    e.version = version;
                    e.chunkNo = chunkNo++;
                    e.text = String.valueOf(c.get("text"));
                    e.textHash = sha1(e.text);
                    tmp.add(e);
                }
            }
            if (tmp.isEmpty()) return;

            // 1) 先吃库里的缓存；hash 模式维度是已知的，dim 对不上直接视为未命中
            Map<String, float[]> cached = loadCache(model, embedder.semantic() ? -1 : props.getEmbeddings().getHashDim());
            List<Entry> miss = new ArrayList<>();
            for (Entry e : tmp) {
                float[] v = cached.get(e.textHash);
                if (v != null) { e.vec = v; loadedFromDb++; } else { miss.add(e); }
            }

            // 2) 只有新片段/换模型才真正调用 embedding
            boolean canPersist = true;
            if (!miss.isEmpty()) {
                List<String> texts = new ArrayList<>(miss.size());
                for (Entry e : miss) texts.add(e.text);
                List<float[]> vecs = embedder.embed(texts);
                computed = miss.size();
                canPersist = !embedder.semantic() || embedder.lastError() == null;
                for (int i = 0; i < miss.size(); i++) miss.get(i).vec = vecs.get(i);
            }

            // 3) 远程失败时不能把哈希向量冒充成语义向量存库，否则下次联网会"读到假货"
            if (embedder.semantic() && embedder.lastError() != null && loadedFromDb > 0) {
                // 库里是语义向量、这次算的是哈希向量 —— 两套空间不能混在一个索引里，整体退化重算
                degraded = true;
                List<String> all = new ArrayList<>(tmp.size());
                for (Entry e : tmp) all.add(e.text);
                List<float[]> vecs = embedder.embed(all);
                for (int i = 0; i < tmp.size(); i++) tmp.get(i).vec = vecs.get(i);
                loadedFromDb = 0;
                computed = tmp.size();
                canPersist = false;
            } else if (embedder.semantic() && embedder.lastError() != null) {
                degraded = true;
                canPersist = false;
            }

            entries.addAll(tmp);
            ready = !entries.isEmpty();

            // 4) 落库 + 清理过期向量（政策改过，老片段没人引用了）
            Set<String> keep = new LinkedHashSet<>();
            for (Entry e : tmp) keep.add(e.textHash);
            try {
                if (canPersist && !miss.isEmpty()) {
                    for (int i = 0; i < miss.size(); i++) {
                        Entry e = miss.get(i);
                        repo.saveVector(e.textHash, model, e.docKey, e.chunkNo, e.vec);
                    }
                }
                repo.pruneVectors(model, keep);
                dbRows = repo.vectorCount();
            } catch (Exception dbErr) {
                // 落库失败只降级成「纯内存」，检索照常工作
                lastError = "向量落库失败（已退回内存）：" + dbErr.getMessage();
                log.warn("向量落库失败，本次仅保留内存索引：{}", dbErr.getMessage());
            }
        } catch (Exception e) {
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            entries.clear();
            ready = false;
        }
    }

    private Map<String, float[]> loadCache(String model, int expectedDim) {
        try {
            Map<String, float[]> all = repo.loadVectors(model);
            if (expectedDim > 0) all.entrySet().removeIf(en -> en.getValue().length != expectedDim);
            if (!all.isEmpty()) {
                // 同一模型下维度必须一致，混维度的脏缓存直接不用
                int dim = all.values().iterator().next().length;
                if (all.values().stream().anyMatch(v -> v.length != dim)) {
                    log.warn("模型 {} 的向量缓存维度不一致，忽略缓存重新计算", model);
                    return Map.of();
                }
            }
            return all;
        } catch (Exception e) {
            log.warn("读取向量缓存失败，本次全部重新计算：{}", e.getMessage());
            return Map.of();
        }
    }

    /** 余弦相似度（向量已归一化，直接点积）。 */
    public List<Hit> search(float[] query, int topK, double minSimilarity) {
        if (!ready || query == null) return List.of();
        List<Hit> hits = new ArrayList<>();
        for (Entry e : entries) {
            double sim = dot(query, e.vec);
            if (sim >= minSimilarity) {
                hits.add(new Hit(e.docKey, e.title, e.version, e.text, Math.round(sim * 1000) / 1000.0));
            }
        }
        hits.sort(Comparator.comparingDouble(Hit::similarity).reversed());
        return hits.size() > topK ? new ArrayList<>(hits.subList(0, topK)) : hits;
    }

    /** 不做门槛的原始 top-k，用于教学对比页展示「两路各自的排序」。 */
    public List<Hit> raw(float[] query, int topK) {
        return search(query, topK, -1.0);
    }

    private static double dot(float[] a, float[] b) {
        int n = Math.min(a.length, b.length);
        double s = 0;
        for (int i = 0; i < n; i++) s += a[i] * b[i];
        return s;
    }

    static String sha1(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }

    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chunks", entries.size());
        m.put("ready", ready);
        m.put("store", "sqlite:policy_vectors");
        m.put("model", model);
        m.put("loaded_from_db", loadedFromDb);
        m.put("computed", computed);
        m.put("db_rows", dbRows);
        m.put("degraded", degraded);
        m.put("error", lastError);
        return m;
    }
}
