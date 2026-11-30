package com.demo.logistics.mcp;

import com.demo.logistics.config.AppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 最小 MCP Client：以子进程方式启动 MCP Server（stdio 传输），
 * 完成 initialize 握手 → tools/list 发现工具 → tools/call 调用。
 */
@Component
public class McpClient {

    private static final Logger log = LoggerFactory.getLogger(McpClient.class);

    private final AppProperties props;
    private final ObjectMapper mapper;

    private Process process;
    private BufferedWriter out;
    private BufferedReader in;
    private final Map<Long, JsonNode> pending = new ConcurrentHashMap<>();
    private final AtomicLong seq = new AtomicLong(0);
    private volatile boolean ready;
    private volatile String lastError;
    private final List<String> tools = new ArrayList<>();
    private final StringBuilder stderr = new StringBuilder();

    public McpClient(AppProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    public synchronized boolean ensureStarted() {
        if (ready) return true;
        if (!props.getMcp().isEnabled()) {
            lastError = "MCP 已在配置中禁用";
            return false;
        }
        try {
            start();
            return true;
        } catch (Exception e) {
            ready = false;
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("MCP server 启动失败，轨迹工具将回退到数据库直查：{}", lastError);
            return false;
        }
    }

    private void start() throws Exception {
        Path script = Paths.get(props.getMcp().getScript()).toAbsolutePath().normalize();
        Path db = Paths.get(props.getMcp().getDb()).toAbsolutePath().normalize();
        ProcessBuilder pb = new ProcessBuilder(props.getMcp().getPython(), "-u",
                script.toString(), db.toString());
        pb.redirectErrorStream(false);
        pb.environment().put("PYTHONIOENCODING", "utf-8");
        process = pb.start();
        out = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        in = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));

        Thread err = new Thread(() -> {
            try (BufferedReader er = new BufferedReader(
                    new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = er.readLine()) != null) {
                    if (stderr.length() < 2000) stderr.append(line).append("\n");
                }
            } catch (Exception ignored) {
            }
        }, "mcp-stderr");
        err.setDaemon(true);
        err.start();

        Thread t = new Thread(this::readLoop, "mcp-reader");
        t.setDaemon(true);
        t.start();

        Thread.sleep(300);
        if (!process.isAlive()) {
            throw new IllegalStateException("MCP server 进程已退出：" + stderr);
        }

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", "2025-06-18");
        params.put("capabilities", Map.of());
        params.put("clientInfo", Map.of("name", "logistics-agent", "version", "1.0.0"));
        JsonNode init = request("initialize", params);
        notify("notifications/initialized", Map.of());

        JsonNode list = request("tools/list", Map.of());
        tools.clear();
        list.path("tools").forEach(n -> tools.add(n.path("name").asText()));

        ready = true;
        lastError = null;
        log.info("MCP server 已连接，发现工具：{}（协议 {}）", tools,
                init.path("serverInfo").path("name").asText("?"));
    }

    private void readLoop() {
        try {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) continue;
                try {
                    JsonNode node = mapper.readTree(line);
                    if (node.has("id") && node.get("id").canConvertToLong()) {
                        pending.put(node.get("id").asLong(), node);
                    }
                } catch (Exception e) {
                    log.debug("MCP 非 JSON 输出：{}", line);
                }
            }
        } catch (Exception e) {
            log.debug("MCP 读线程结束：{}", e.getMessage());
        } finally {
            ready = false;
        }
    }

    private void send(Object msg) throws Exception {
        out.write(mapper.writeValueAsString(msg));
        out.write("\n");
        out.flush();
    }

    private void notify(String method, Object params) throws Exception {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("jsonrpc", "2.0");
        msg.put("method", method);
        msg.put("params", params);
        send(msg);
    }

    private JsonNode request(String method, Object params) throws Exception {
        long id = seq.incrementAndGet();
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("jsonrpc", "2.0");
        msg.put("id", id);
        msg.put("method", method);
        msg.put("params", params);
        send(msg);
        long deadline = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode node = pending.remove(id);
            if (node != null) {
                if (node.has("error")) throw new IllegalStateException(node.get("error").path("message").asText());
                return node.path("result");
            }
            Thread.sleep(20);
        }
        throw new TimeoutException("MCP 调用超时：" + method
                + (stderr.length() > 0 ? " / stderr=" + stderr.toString().trim() : ""));
    }

    public String callTool(String name, Map<String, Object> args) {
        if (!ensureStarted()) throw new IllegalStateException("MCP 不可用：" + lastError);
        try {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("name", name);
            params.put("arguments", args);
            JsonNode result = request("tools/call", params);
            JsonNode content = result.path("content");
            if (content.isArray() && content.size() > 0) {
                return content.get(0).path("text").asText();
            }
            return result.toString();
        } catch (Exception e) {
            lastError = e.getMessage();
            throw new IllegalStateException("MCP 调用失败：" + e.getMessage(), e);
        }
    }

    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ready", ready);
        m.put("tools", tools);
        m.put("error", lastError);
        return m;
    }

    @PreDestroy
    public void close() {
        try {
            if (process != null && process.isAlive()) process.destroy();
        } catch (Exception ignored) {
        }
    }
}
