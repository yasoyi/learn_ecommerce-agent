package com.demo.logistics.rag;

import com.demo.logistics.db.Repo;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 政策知识库服务：负责「灌库 → 建索引 → 检索」的编排。
 *
 * 索引有两份，粒度完全对齐（同一批 chunk）：
 *   1) PolicyIndex  ：BM25（词法/稀疏）
 *   2) VectorIndex  ：稠密向量 + 余弦（暴力精确检索）
 * 查询由 HybridRetriever 负责双路召回 + RRF 融合，这里只做数据与配置的连接。
 */
@Service
public class PolicyService {

    private final Repo repo;
    private final PolicyIndex index;
    private final VectorIndex vectors;
    private final EmbeddingClient embedder;
    private final HybridRetriever retriever;

    public PolicyService(Repo repo, PolicyIndex index, VectorIndex vectors,
                         EmbeddingClient embedder, HybridRetriever retriever) {
        this.repo = repo;
        this.index = index;
        this.vectors = vectors;
        this.embedder = embedder;
        this.retriever = retriever;
    }

    public synchronized void reindex() {
        List<Map<String, Object>> rows = repo.policiesWithContent();
        index.rebuild(rows);
        vectors.rebuild(rows, index, embedder);
        for (Map<String, Object> row : rows) {
            String key = String.valueOf(row.get("doc_key"));
            List<String> texts = new ArrayList<>();
            index.chunksOf(key).forEach(m -> texts.add(String.valueOf(m.get("text"))));
            repo.saveChunks(key, texts);
        }
    }

    /** 检索入口：具体走 bm25 / vector / hybrid 由 app.rag.mode 决定。 */
    public List<PolicyIndex.Hit> search(String query) {
        return retriever.search(query, 3);
    }

    /** 教学对比用：一次返回两路原始排序 + 融合结果。 */
    public Map<String, Object> compare(String query) {
        return retriever.compare(query);
    }

    public Map<String, Object> status() {
        return retriever.status();
    }

    public int chunkCount() { return index.size(); }

    /** 首次启动时把 resources/policies 下的 Markdown 灌进数据库。 */
    public void seedFromResources() {
        seed(false);
    }

    /** 只在缺文档时补充（升级历史库时用，不覆盖运营已经替换过的版本）。 */
    public void ensureFromResources() {
        seed(true);
    }

    private void seed(boolean onlyMissing) {
        try {
            Resource[] files = new PathMatchingResourcePatternResolver()
                    .getResources("classpath:policies/*.md");
            for (Resource r : files) {
                String fileName = r.getFilename() == null ? "" : r.getFilename();
                String docKey = "policy-" + fileName.replaceAll("^\\d+-", "").replaceAll("\\.md$", "");
                if (onlyMissing && repo.policy(docKey) != null) continue;
                String content = new String(r.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                String title = fileName;
                for (String line : content.split("\n")) {
                    if (line.startsWith("# ")) { title = line.substring(2).trim(); break; }
                }
                repo.replacePolicy(docKey, title, content, "system");
            }
        } catch (Exception e) {
            throw new IllegalStateException("加载内置政策失败", e);
        }
    }

    public Map<String, Object> replace(String docKey, String title, String content, String actor) {
        repo.replacePolicy(docKey, title, content, actor);
        reindex();
        return repo.policy(docKey);
    }
}
