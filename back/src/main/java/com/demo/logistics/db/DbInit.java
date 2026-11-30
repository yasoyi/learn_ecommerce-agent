package com.demo.logistics.db;

import com.demo.logistics.rag.PolicyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;

@Component
public class DbInit implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DbInit.class);

    private final JdbcTemplate jdbc;
    private final Repo repo;
    private final PolicyService policyService;

    public DbInit(JdbcTemplate jdbc, Repo repo, PolicyService policyService) {
        this.jdbc = jdbc;
        this.repo = repo;
        this.policyService = policyService;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        jdbc.execute("PRAGMA journal_mode=WAL");
        jdbc.execute("PRAGMA busy_timeout=5000");
        try (Connection conn = jdbc.getDataSource().getConnection()) {
            ScriptUtils.executeSqlScript(conn, encoded("schema.sql"));
            migrateOrders(conn);
            if (repo.countOrders(OrdersFilter.of()) == 0) {
                ScriptUtils.executeSqlScript(conn, encoded("seed.sql"));
                log.info("已导入种子数据");
            }
        }
        if (repo.policies().isEmpty()) {
            policyService.seedFromResources();
            log.info("已导入内置政策文档 {} 篇", repo.policies().size());
        } else {
            policyService.ensureFromResources();
        }
        policyService.reindex();
        log.info("启动完成：订单 {} 条，政策 {} 篇，RAG 片段 {} 个，测试样本 {} 条",
                repo.countOrders(OrdersFilter.of()), repo.policies().size(),
                policyService.chunkCount(), repo.samples().size());
    }

    private EncodedResource encoded(String path) {
        return new EncodedResource(new ClassPathResource(path), StandardCharsets.UTF_8);
    }

    /** 老的 logistics.db 里没有新加的收件人/取货字段，启动时补列，避免历史库直接报错。 */
    private void migrateOrders(Connection conn) throws Exception {
        addColumnIfMissing(conn, "orders", "receiver", "TEXT");
        addColumnIfMissing(conn, "orders", "pickup_address", "TEXT");
        addColumnIfMissing(conn, "orders", "pickup_time", "TEXT");
        addColumnIfMissing(conn, "orders", "material", "TEXT");
    }

    private void addColumnIfMissing(Connection conn, String table, String column, String ddl) throws Exception {
        boolean exists = false;
        try (var ps = conn.prepareStatement("PRAGMA table_info(" + table + ")");
             var rs = ps.executeQuery()) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    exists = true;
                    break;
                }
            }
        }
        if (!exists) {
            try (var st = conn.createStatement()) {
                st.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + ddl);
                log.info("已补齐字段 {}.{}", table, column);
            }
        }
    }
}
