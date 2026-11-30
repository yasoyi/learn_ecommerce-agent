package com.demo.logistics.rag;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 词法检索器：字符二元组 + BM25（稀疏检索，没有向量）。
 * 演示项目要求「本机零依赖可复现」，BM25 对小语料足够稳定；
 * 检索接口保持独立，升级成 embedding / hybrid 时只需要替换上层组装方式。
 */
@Component
public class PolicyIndex {

    public record Hit(String docKey, String title, int version, String chunk, double score, double coverage) {}

    private static class Doc {
        String docKey;
        String title;
        int version;
        String text;
        List<String> tokens = new ArrayList<>();
        Map<String, Integer> tf = new HashMap<>();
        int len;
    }

    private final List<Doc> docs = new ArrayList<>();
    private final Map<String, Integer> df = new HashMap<>();
    private int n;
    private double avgLen;

    private static final double K1 = 1.2;
    private static final double B = 0.75;

    public int size() { return docs.size(); }

    public void rebuild(List<Map<String, Object>> policies) {
        docs.clear();
        df.clear();
        for (Map<String, Object> p : policies) {
            String key = String.valueOf(p.get("doc_key"));
            String title = String.valueOf(p.get("title"));
            int version = p.get("version") == null ? 1 : ((Number) p.get("version")).intValue();
            String content = String.valueOf(p.get("content"));
            for (String chunkText : chunk(content)) {
                List<String> tokens = tokenize(chunkText);
                if (tokens.isEmpty()) continue;
                Doc d = new Doc();
                d.docKey = key;
                d.title = title;
                d.version = version;
                d.text = chunkText;
                d.tokens = tokens;
                d.len = tokens.size();
                for (String t : tokens) d.tf.merge(t, 1, Integer::sum);
                Set<String> uniq = new HashSet<>(d.tf.keySet());
                uniq.forEach(t -> df.merge(t, 1, Integer::sum));
                docs.add(d);
            }
        }
        n = docs.size();
        int total = 0;
        for (Doc d : docs) total += d.len;
        avgLen = n == 0 ? 0 : (double) total / n;
    }

    public List<Map<String, Object>> chunksOf(String docKey) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Doc d : docs) {
            if (!d.docKey.equals(docKey)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("text", d.text);
            out.add(m);
        }
        return out;
    }

    public List<Hit> search(String query, int topK, double minCoverage) {
        List<String> q = tokenize(query);
        if (q.isEmpty() || docs.isEmpty()) return List.of();
        Set<String> qSet = new HashSet<>(q);

        List<Hit> hits = new ArrayList<>();
        for (Doc d : docs) {
            double score = 0;
            int matched = 0;
            for (String t : qSet) {
                int tf = d.tf.getOrDefault(t, 0);
                if (tf == 0) continue;
                matched++;
                int docFreq = df.getOrDefault(t, 0);
                double idf = Math.log(1 + (n - docFreq + 0.5) / (docFreq + 0.5));
                score += idf * (tf * (K1 + 1)) / (tf + K1 * (1 - B + B * d.len / Math.max(avgLen, 1)));
            }
            double coverage = (double) matched / qSet.size();
            if (coverage >= minCoverage && score > 0) {
                hits.add(new Hit(d.docKey, d.title, d.version, d.text, score, coverage));
            }
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return hits.size() > topK ? new ArrayList<>(hits.subList(0, topK)) : hits;
    }

    // ---------------------------------------------------------------- 文本处理

    public static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cjk = new StringBuilder();
        StringBuilder latin = new StringBuilder();
        for (char ch : s.toLowerCase().toCharArray()) {
            if (isCjk(ch)) {
                if (latin.length() > 0) { out.add(latin.toString()); latin.setLength(0); }
                cjk.append(ch);
            } else if (Character.isLetterOrDigit(ch)) {
                if (cjk.length() > 0) flushCjk(cjk, out);
                latin.append(ch);
            } else {
                if (cjk.length() > 0) flushCjk(cjk, out);
                if (latin.length() > 0) { out.add(latin.toString()); latin.setLength(0); }
            }
        }
        if (cjk.length() > 0) flushCjk(cjk, out);
        if (latin.length() > 0) out.add(latin.toString());
        return out;
    }

    private static void flushCjk(StringBuilder sb, List<String> out) {
        String s = sb.toString();
        sb.setLength(0);
        if (s.length() == 1) { out.add(s); return; }
        for (int i = 0; i < s.length() - 1; i++) out.add(s.substring(i, i + 2));
    }

    private static boolean isCjk(char ch) {
        return ch >= 0x4E00 && ch <= 0x9FFF;
    }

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
}
