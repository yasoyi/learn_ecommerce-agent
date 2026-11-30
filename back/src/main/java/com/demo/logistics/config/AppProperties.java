package com.demo.logistics.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private String currentUser = "欧德阳";
    private String adminDir = "../front";
    private String userDir = "../user_front";
    private Llm llm = new Llm();
    private Mcp mcp = new Mcp();
    private Rag rag = new Rag();
    private Embeddings embeddings = new Embeddings();

    public String getCurrentUser() { return currentUser; }
    public void setCurrentUser(String currentUser) { this.currentUser = currentUser; }
    public String getAdminDir() { return adminDir; }
    public void setAdminDir(String adminDir) { this.adminDir = adminDir; }
    public String getUserDir() { return userDir; }
    public void setUserDir(String userDir) { this.userDir = userDir; }
    public Llm getLlm() { return llm; }
    public void setLlm(Llm llm) { this.llm = llm; }
    public Mcp getMcp() { return mcp; }
    public void setMcp(Mcp mcp) { this.mcp = mcp; }
    public Rag getRag() { return rag; }
    public void setRag(Rag rag) { this.rag = rag; }
    public Embeddings getEmbeddings() { return embeddings; }
    public void setEmbeddings(Embeddings embeddings) { this.embeddings = embeddings; }

    /** 检索策略：bm25 / vector / hybrid（默认 hybrid）。 */
    public static class Rag {
        private String mode = "hybrid";
        private int rrfK = 60;
        private int recallN = 50;
        private double minSimilarity = 0.55;
        private double hashMinSimilarity = 0.22;

        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }
        public int getRrfK() { return rrfK; }
        public void setRrfK(int rrfK) { this.rrfK = rrfK; }
        public int getRecallN() { return recallN; }
        public void setRecallN(int recallN) { this.recallN = recallN; }
        public double getMinSimilarity() { return minSimilarity; }
        public double getHashMinSimilarity() { return hashMinSimilarity; }
        public void setHashMinSimilarity(double hashMinSimilarity) { this.hashMinSimilarity = hashMinSimilarity; }
        public void setMinSimilarity(double minSimilarity) { this.minSimilarity = minSimilarity; }
    }

    /** 向量化：hash（离线特征哈希，仅验证链路）/ openai（OpenAI 兼容 /embeddings，真语义）。 */
    public static class Embeddings {
        private String provider = "hash";
        private String baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";
        private String model = "text-embedding-v3";
        private String apiKey = "";
        private int hashDim = 512;

        public String getProvider() { return provider; }
        public void setProvider(String provider) { this.provider = provider; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public int getHashDim() { return hashDim; }
        public void setHashDim(int hashDim) { this.hashDim = hashDim; }
    }

    public static class Llm {
        private String baseUrl = "https://api.deepseek.com/v1";
        private String model = "deepseek-chat";
        private String apiKey = "";

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    }

    public static class Mcp {
        private boolean enabled = true;
        private String python = "python";
        private String script = "../mcp/waybill_mcp_server.py";
        private String db = "./logistics.db";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getPython() { return python; }
        public void setPython(String python) { this.python = python; }
        public String getScript() { return script; }
        public void setScript(String script) { this.script = script; }
        public String getDb() { return db; }
        public void setDb(String db) { this.db = db; }
    }
}
