package com.minidmp.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;

/**
 * 启动时自动校准 H2 元数据库自增序列，避免 data-init.sql 显式写入主键后引发主键冲突。
 */
@Component
public class MetaSequenceInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MetaSequenceInitializer.class);

    private static final List<String> SEEDED_TABLES = List.of(
            "dmp_datasource",
            "dmp_business_domain",
            "dmp_table_asset",
            "dmp_column_asset",
            "dmp_semantic_model",
            "dmp_dimension",
            "dmp_metric_definition",
            "dmp_dqc_rule",
            "dmp_security_policy",
            "dmp_row_level_policy",
            "dmp_api_client"
    );

    private final JdbcTemplate metaJdbc;
    private final DataSource dataSource;

    public MetaSequenceInitializer(JdbcTemplate metaJdbc, DataSource dataSource) {
        this.metaJdbc = metaJdbc;
        this.dataSource = dataSource;
    }

    @Override
    public void run(ApplicationArguments args) {
        try (Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product == null || !product.toLowerCase().contains("h2")) {
                return;
            }
            for (String table : SEEDED_TABLES) {
                Long maxId = metaJdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM " + table, Long.class);
                long nextId = (maxId == null ? 0L : maxId) + 1L;
                metaJdbc.execute("ALTER TABLE " + table + " ALTER COLUMN id RESTART WITH " + nextId);
            }
            log.info("Synchronized H2 identity sequences for {} metadata tables.", SEEDED_TABLES.size());
        } catch (Exception e) {
            log.warn("Skipped H2 sequence sync: {}", e.getMessage());
        }
    }
}
