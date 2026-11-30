package com.demo.logistics.api;

import com.demo.logistics.agent.Catalog;
import com.demo.logistics.config.AppProperties;
import com.demo.logistics.db.OrdersFilter;
import com.demo.logistics.db.Repo;
import com.demo.logistics.rag.PolicyService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class DataController {

    private final Repo repo;
    private final PolicyService policyService;
    private final AppProperties props;

    public DataController(Repo repo, PolicyService policyService, AppProperties props) {
        this.repo = repo;
        this.policyService = policyService;
        this.props = props;
    }

    // ---------------------------------------------------------------- RAG 诊断

    /** 双路对比：BM25 / 向量 / RRF 融合各自的排序，教学演示用。 */
    @GetMapping("/rag/compare")
    public Map<String, Object> ragCompare(@RequestParam String query) {
        return policyService.compare(query);
    }

    @GetMapping("/rag/status")
    public Map<String, Object> ragStatus() {
        return policyService.status();
    }

    // ---------------------------------------------------------------- 用户端

    @GetMapping("/my/profile")
    public Map<String, Object> profile() {
        return Map.of("name", props.getCurrentUser(), "role", "test_user");
    }

    @GetMapping("/my/orders")
    public Map<String, Object> myOrders(@RequestParam(defaultValue = "50") int limit) {
        OrdersFilter f = OrdersFilter.of().customer(props.getCurrentUser());
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (String s : Catalog.STATUSES) byStatus.put(s, 0L);
        repo.findOrders(f, 1000).forEach(r -> byStatus.merge(String.valueOf(r.get("ship_status")), 1L, Long::sum));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", repo.countOrders(f));
        out.put("byStatus", byStatus);
        out.put("items", repo.findOrders(f, limit));
        return out;
    }

    @GetMapping("/my/orders/{orderNo}")
    public Map<String, Object> myOrder(@PathVariable String orderNo) {
        Map<String, Object> o = repo.order(orderNo);
        if (o == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在");
        if (!props.getCurrentUser().equals(String.valueOf(o.get("customer_name")))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只能查看本人订单");
        }
        Map<String, Object> out = new LinkedHashMap<>(o);
        out.put("tracks", repo.tracks(orderNo));
        return out;
    }

    @GetMapping("/my/orders/{orderNo}/tracks")
    public Map<String, Object> myTracks(@PathVariable String orderNo) {
        Map<String, Object> o = repo.order(orderNo);
        if (o == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在");
        if (!props.getCurrentUser().equals(String.valueOf(o.get("customer_name")))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只能查看本人订单");
        }
        return Map.of("orderNo", orderNo, "tracks", repo.tracks(orderNo));
    }

    @GetMapping("/my/tickets")
    public Map<String, Object> myTickets() {
        return Map.of("items", repo.tickets().stream()
                .filter(t -> props.getCurrentUser().equals(String.valueOf(t.get("customer_name"))))
                .toList());
    }

    // ---------------------------------------------------------------- 厂家端

    @GetMapping("/admin/orders")
    public Map<String, Object> adminOrders(
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String customer,
            @RequestParam(required = false) String country,
            @RequestParam(required = false) String region,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String goods,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "50") int limit) {
        OrdersFilter f = OrdersFilter.of().orderNo(orderNo).customer(customer).country(country)
                .region(region).status(status).goods(goods).keyword(keyword);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", repo.countOrders(f));
        out.put("filter", f.describe());
        out.put("items", repo.findOrders(f, limit));
        return out;
    }

    @GetMapping("/admin/stats")
    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", repo.countOrders(OrdersFilter.of()));
        out.put("byStatus", repo.statusStats());
        out.put("byCountry", repo.countryStats());
        out.put("tickets", repo.ticketCount());
        return out;
    }

    @GetMapping("/admin/policies")
    public Map<String, Object> policies() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", repo.policies());
        out.put("chunks", policyService.chunkCount());
        return out;
    }

    @GetMapping("/admin/policies/{docKey}")
    public Map<String, Object> policy(@PathVariable String docKey) {
        Map<String, Object> p = repo.policy(docKey);
        if (p == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "政策不存在");
        return p;
    }

    public record PolicyRequest(String docKey, String title, String content) {}

    @PostMapping("/admin/policies")
    public Map<String, Object> savePolicy(@RequestBody PolicyRequest req) {
        if (req.title() == null || req.title().isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标题必填");
        if (req.content() == null || req.content().length() < 20) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "正文至少 20 字");
        String key = req.docKey() == null || req.docKey().isBlank() ? "policy-" + System.currentTimeMillis() : req.docKey();
        Map<String, Object> doc = policyService.replace(key, req.title(), req.content(), "admin-ui");
        Map<String, Object> out = new LinkedHashMap<>(doc);
        out.put("chunks", policyService.chunkCount());
        return out;
    }

    @GetMapping("/admin/logs")
    public Map<String, Object> logs(@RequestParam(defaultValue = "30") int limit) {
        return Map.of("items", repo.logs(limit));
    }

    @GetMapping("/admin/db/stats")
    public Map<String, Object> dbStats() {
        Map<String, Long> counts = new LinkedHashMap<>(repo.tableCounts());
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tables", counts);
        out.put("totalRows", total);
        return out;
    }

    @GetMapping("/admin/tickets")
    public List<Map<String, Object>> tickets() {
        return repo.tickets();
    }
}
