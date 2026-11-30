package com.demo.logistics.rag;

import com.demo.logistics.config.AppProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 双路召回 + RRF 融合。
 *
 *   query ──┬─ BM25 召回 top-N ────────┐
 *           └─ 向量召回 top-N ────────┴─ RRF(k=60) 融合 ── top-K 给模型
 *
 * 为什么用 RRF（Reciprocal Rank Fusion）而不是加权分数：
 *   BM25 分数无界（可能 12.3），余弦相似度固定在 [-1,1]，两者量纲不可比；
 *   融合「排名」比融合「分数」稳：score(d) = Σ 1/(k + rank_i(d))。
 *
 * 为什么两路都要设门槛：
 *   BM25 靠 coverage（命中词占比≥0.30）防「沾边硬答」；
 *   向量靠 min-similarity 防「语义相近但无关」。门槛不设，两路都会把垃圾塞进最终 top-K。
 */
@Component
public class HybridRetriever {

    public enum Mode { BM25, VECTOR, HYBRID }

    private final PolicyIndex bm25;
    private final VectorIndex vectors;
    private final EmbeddingClient embedder;
    private final AppProperties props;

    public HybridRetriever(PolicyIndex bm25, VectorIndex vectors, EmbeddingClient embedder, AppProperties props) {
        this.bm25 = bm25;
        this.vectors = vectors;
        this.embedder = embedder;
        this.props = props;
    }

    public Mode mode() {
        String m = props.getRag().getMode();
        if (m == null) return Mode.HYBRID;
        return switch (m.trim().toLowerCase()) {
            case "bm25" -> Mode.BM25;
            case "vector" -> Mode.VECTOR;
            default -> Mode.HYBRID;
        };
    }

    public List<PolicyIndex.Hit> search(String query, int topK) {
        Mode mode = mode();
        int recall = Math.max(topK, props.getRag().getRecallN());

        List<PolicyIndex.Hit> lex = mode == Mode.VECTOR ? List.of() : bm25.search(query, recall, 0.30);
        List<VectorIndex.Hit> vec = mode == Mode.BM25 ? List.of() : vectorHits(query, recall);

        List<PolicyIndex.Hit> out;
        if (mode == Mode.BM25) {
            out = new ArrayList<>(lex);
        } else if (mode == Mode.VECTOR) {
            out = new ArrayList<>();
            for (VectorIndex.Hit h : vec) {
                out.add(new PolicyIndex.Hit(h.docKey(), h.title(), h.version(), h.chunk(), h.similarity(), h.similarity()));
            }
        } else {
            out = fuse(lex, vec);
        }
        return out.size() > topK ? new ArrayList<>(out.subList(0, topK)) : out;
    }

    private List<VectorIndex.Hit> vectorHits(String query, int recall) {
        if (!vectors.ready()) return List.of();
        try {
            float[] q = embedder.embedOne(query);
            return vectors.search(q, recall, gate());
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 余弦门槛：真语义向量与离线哈希向量的相似度分布不同，用两个阈值分别卡。 */
    public double gate() {
        return embedder.semantic() ? props.getRag().getMinSimilarity()
                : props.getRag().getHashMinSimilarity();
    }

    /** RRF 融合：两路各自按名次贡献分数，同一片段（docKey+正文）合并。 */
    private List<PolicyIndex.Hit> fuse(List<PolicyIndex.Hit> lex, List<VectorIndex.Hit> vec) {
        int k = Math.max(1, props.getRag().getRrfK());
        Map<String, PolicyIndex.Hit> byKey = new LinkedHashMap<>();
        Map<String, Double> score = new LinkedHashMap<>();

        for (int i = 0; i < lex.size(); i++) {
            PolicyIndex.Hit h = lex.get(i);
            String key = h.docKey() + "\u0001" + h.chunk();
            byKey.putIfAbsent(key, h);
            score.merge(key, 1.0 / (k + i + 1), Double::sum);
        }
        for (int i = 0; i < vec.size(); i++) {
            VectorIndex.Hit h = vec.get(i);
            String key = h.docKey() + "\u0001" + h.chunk();
            byKey.putIfAbsent(key, new PolicyIndex.Hit(h.docKey(), h.title(), h.version(),
                    h.chunk(), 0, h.similarity()));
            score.merge(key, 1.0 / (k + i + 1), Double::sum);
        }

        List<Map.Entry<String, Double>> ranked = new ArrayList<>(score.entrySet());
        ranked.sort(Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue).reversed());

        List<PolicyIndex.Hit> out = new ArrayList<>();
        for (Map.Entry<String, Double> e : ranked) {
            PolicyIndex.Hit base = byKey.get(e.getKey());
            out.add(new PolicyIndex.Hit(base.docKey(), base.title(), base.version(), base.chunk(),
                    Math.round(e.getValue() * 10000) / 10000.0,
                    base.coverage()));      // 仅 BM25 侧有 coverage，向量侧为 0
        }
        return out;
    }

    /** 教学对比：两路各自的原始排序 + 融合后结果，一次看清差异。 */
    public Map<String, Object> compare(String query) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", query);
        out.put("mode", mode().name().toLowerCase());
        out.put("embedding", embedder.status());
        out.put("bm25_gate", "coverage ≥ 0.30");
        out.put("vector_gate", "cosine ≥ " + gate());

        List<Map<String, Object>> lex = new ArrayList<>();
        List<PolicyIndex.Hit> rawLex = bm25.search(query, 5, 0.0);
        for (PolicyIndex.Hit h : rawLex) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("doc_key", h.docKey());
            m.put("title", h.title());
            m.put("score", Math.round(h.score() * 100) / 100.0);
            m.put("coverage", Math.round(h.coverage() * 100) / 100.0);
            m.put("pass_gate", h.coverage() >= 0.30);
            m.put("excerpt", head(h.chunk()));
            lex.add(m);
        }
        out.put("bm25_top5", lex);

        List<Map<String, Object>> vec = new ArrayList<>();
        try {
            float[] q = embedder.embedOne(query);
            for (VectorIndex.Hit h : vectors.raw(q, 5)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("doc_key", h.docKey());
                m.put("title", h.title());
                m.put("similarity", h.similarity());
                m.put("pass_gate", h.similarity() >= gate());
                m.put("excerpt", head(h.chunk()));
                vec.add(m);
            }
        } catch (Exception e) {
            out.put("vector_error", e.getMessage());
        }
        out.put("vector_top5", vec);

        List<Map<String, Object>> hybrid = new ArrayList<>();
        for (PolicyIndex.Hit h : search(query, 5)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("doc_key", h.docKey());
            m.put("title", h.title());
            m.put("rrf_score", h.score());
            m.put("excerpt", head(h.chunk()));
            hybrid.add(m);
        }
        out.put("hybrid_top5", hybrid);
        return out;
    }

    private static String head(String chunk) {
        String s = chunk.replaceAll("^#+\\s*", "").replace("\n", " ").trim();
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }

    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode().name().toLowerCase());
        m.put("rrf_k", props.getRag().getRrfK());
        m.put("recall_n", props.getRag().getRecallN());
        m.put("min_similarity", gate());
        m.put("bm25_chunks", bm25.size());
        m.put("vector", vectors.status());
        m.put("embedding", embedder.status());
        return m;
    }
}
