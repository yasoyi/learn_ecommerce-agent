package com.demo.logistics.api;

import com.demo.logistics.agent.SessionMemory;
import com.demo.logistics.db.Repo;
import com.demo.logistics.rag.PolicyService;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 测试支持接口：读取测试样本、回写结果、一键重置演示数据。 */
@RestController
@RequestMapping("/api/test")
public class TestController {

    private final Repo repo;
    private final PolicyService policyService;
    private final JdbcTemplate jdbc;
    private final SessionMemory memory;

    public TestController(Repo repo, PolicyService policyService, JdbcTemplate jdbc, SessionMemory memory) {
        this.repo = repo;
        this.policyService = policyService;
        this.jdbc = jdbc;
        this.memory = memory;
    }

    @GetMapping("/cases")
    public List<Map<String, Object>> cases() {
        return repo.samples();
    }

    @PostMapping("/cases/{id}/result")
    public Map<String, Object> record(@PathVariable long id, @RequestBody Map<String, Object> body) {
        boolean pass = Boolean.TRUE.equals(body.get("pass"));
        String reply = String.valueOf(body.getOrDefault("reply", ""));
        repo.updateSampleResult(id, pass, reply);
        return Map.of("id", id, "pass", pass);
    }

    /** 把数据库恢复到种子状态，保证测试可以反复跑。 */
    @PostMapping("/reset")
    public Map<String, Object> reset() throws Exception {
        for (String t : List.of("orders", "order_tracks", "policies", "policy_chunks",
                "tickets", "agent_logs", "nl_test_samples", "users")) {
            jdbc.execute("delete from " + t);
        }
        try (Connection conn = jdbc.getDataSource().getConnection()) {
            ScriptUtils.executeSqlScript(conn,
                    new EncodedResource(new ClassPathResource("seed.sql"), StandardCharsets.UTF_8));
        }
        policyService.seedFromResources();
        policyService.reindex();
        memory.clear();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orders", repo.countOrders(com.demo.logistics.db.OrdersFilter.of()));
        out.put("policies", repo.policies().size());
        out.put("testCases", repo.samples().size());
        out.put("rows", repo.tableCounts());
        return out;
    }
}
