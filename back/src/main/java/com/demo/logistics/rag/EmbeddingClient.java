package com.demo.logistics.rag;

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
import java.util.concurrent.ConcurrentHashMap;

/**
 * 向量化客户端：把文本变成定长浮点向量。
 *
 * 两种 provider：
 *  - hash  ：离线「特征哈希」，token → 槽位 + 符号，L2 归一化。确定性、0 成本、无网络，
 *            但本质仍是词法余弦，不具备语义能力 —— 仅用于离线验证「双路召回 + RRF」链路。
 *  - openai：OpenAI 兼容 /embeddings（阿里百炼 DashScope、火山方舟 Ark 都是这个形状），真语义。
 *
 * 两条硬规则：① 向量一律 L2 归一化（后续用点积=余弦）；② 同一段文本走缓存，避免重建索引时重复计费。
 */
@Component
public class EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClient.class);
    /** 百炼 text-embedding-v3 单次最多 10 条，按 10 切批最稳。 */
    private static final int BATCH = 10;

    private final AppProperties props;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, float[]> cache = new ConcurrentHashMap<>();
    private volatile String lastError;

    public EmbeddingClient(AppProperties props) {
        this.props = props;
    }

    public String provider() {
        String p = props.getEmbeddings().getProvider();
        return p == null || p.isBlank() ? "hash" : p.trim().toLowerCase();
    }

    /** true = 真语义向量；false = 离线哈希（只验证链路，不代表语义能力）。 */
    public boolean semantic() {
        return "openai".equals(provider());
    }

    public String model() {
        return "openai".equals(provider()) ? props.getEmbeddings().getModel() : "hash-" + props.getEmbeddings().getHashDim();
    }

    public String lastError() {
        return lastError;
    }

    public int dim() {
        float[] v = !cache.isEmpty() ? cache.values().iterator().next() : null;
        return v != null ? v.length : props.getEmbeddings().getHashDim();
    }

    /**
     * 批量向量化：命中缓存的不再请求。
     * 返回顺序与入参一致。
     */
    public List<float[]> embed(List<String> texts) {
        List<float[]> out = new ArrayList<>(texts.size());
        for (String t : texts) out.add(null);

        List<String> miss = new ArrayList<>();
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            String t = texts.get(i) == null ? "" : texts.get(i);
            float[] v = cache.get(t);
            if (v == null) { miss.add(t); slots.add(i); }
            else out.set(i, v);
        }
        if (miss.isEmpty()) return out;

        if (!semantic()) {
            for (int i = 0; i < miss.size(); i++) {
                float[] v = hashEmbed(miss.get(i));
                cache.put(miss.get(i), v);
                out.set(slots.get(i), v);
            }
            return out;
        }

        try {
            for (int from = 0; from < miss.size(); from += BATCH) {
                int to = Math.min(miss.size(), from + BATCH);
                List<float[]> got = remote(miss.subList(from, to));
                for (int i = from; i < to; i++) {
                    float[] v = got.get(i - from);
                    cache.put(miss.get(i), v);
                    out.set(slots.get(i), v);
                }
            }
            lastError = null;
        } catch (Exception e) {
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("向量化失败，回退离线哈希：{}", lastError);
            for (int i = 0; i < miss.size(); i++) {
                if (out.get(slots.get(i)) != null) continue;
                float[] v = hashEmbed(miss.get(i));
                // 故意不写缓存：这是降级产物，联网恢复后必须能重新拿到真语义向量
                out.set(slots.get(i), v);
            }
        }
        return out;
    }

    public float[] embedOne(String text) {
        return embed(List.of(text == null ? "" : text)).get(0);
    }

    // ---------------------------------------------------------------- 离线哈希

    private float[] hashEmbed(String text) {
        int dim = Math.max(64, props.getEmbeddings().getHashDim());
        float[] v = new float[dim];
        for (String token : PolicyIndex.tokenize(text)) {
            int h = token.hashCode();
            int slot = Math.floorMod(h, dim);
            v[slot] += (h & 1) == 0 ? 1f : -1f;      // 符号哈希，抵消碰撞偏置
        }
        return normalize(v);
    }

    // ---------------------------------------------------------------- 远程

    private List<float[]> remote(List<String> texts) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.getEmbeddings().getModel());
        body.put("input", texts);
        body.put("encoding_format", "float");

        String base = props.getEmbeddings().getBaseUrl().replaceAll("/$", "");
        URL url = new URL(base + "/embeddings");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Authorization", "Bearer " + props.getEmbeddings().getApiKey());
        conn.setDoOutput(true);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(mapper.writeValueAsBytes(body));
        }
        int code = conn.getResponseCode();
        if (code >= 300) {
            StringBuilder err = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) err.append(line);
            } catch (Exception ignore) {
            }
            throw new IllegalStateException("embeddings HTTP " + code + " " + err);
        }

        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        JsonNode data = mapper.readTree(sb.toString()).path("data");
        List<float[]> out = new ArrayList<>();
        for (JsonNode item : data) {
            JsonNode arr = item.path("embedding");
            float[] v = new float[arr.size()];
            for (int i = 0; i < arr.size(); i++) v[i] = (float) arr.get(i).asDouble();
            out.add(normalize(v));
        }
        if (out.size() != texts.size()) {
            throw new IllegalStateException("embeddings 返回条数不匹配：" + out.size() + " != " + texts.size());
        }
        return out;
    }

    static float[] normalize(float[] v) {
        double sum = 0;
        for (float x : v) sum += (double) x * x;
        double len = Math.sqrt(sum);
        if (len == 0) return v;
        for (int i = 0; i < v.length; i++) v[i] = (float) (v[i] / len);
        return v;
    }

    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("provider", provider());
        m.put("semantic", semantic());
        m.put("model", model());
        m.put("dim", dim());
        m.put("cached", cache.size());
        m.put("error", lastError);
        return m;
    }
}
