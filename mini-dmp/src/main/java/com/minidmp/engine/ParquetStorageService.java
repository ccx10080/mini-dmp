package com.minidmp.engine;

import com.minidmp.config.DuckDbConfig;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parquet 存算分离服务（M5 多节点演进底座）：
 * 写节点将分层表落盘为 ZSTD 压缩 Parquet；多节点集群以无状态内存 DuckDB 并发直读 Parquet，彻底规避单文件写锁。
 */
@Service
public class ParquetStorageService {

    private final DuckDbConfig duckDbConfig;

    public ParquetStorageService(DuckDbConfig duckDbConfig) {
        this.duckDbConfig = duckDbConfig;
    }

    public Map<String, Object> exportTableToParquet(String sourceTable, String outputPath) {
        long start = System.currentTimeMillis();
        try {
            Path target = Path.of(outputPath).toAbsolutePath();
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            String safePath = target.toString().replace("'", "''");
            String copySql = "COPY (SELECT * FROM " + sourceTable + ") TO '" + safePath + "' (FORMAT PARQUET, COMPRESSION ZSTD)";
            try (Connection conn = duckDbConfig.openConnection(); Statement stmt = conn.createStatement()) {
                stmt.execute(copySql);
            }
            long sizeBytes = Files.exists(target) ? Files.size(target) : 0L;
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("sourceTable", sourceTable);
            res.put("parquetPath", target.toString());
            res.put("sizeBytes", sizeBytes);
            res.put("durationMs", System.currentTimeMillis() - start);
            return res;
        } catch (Exception e) {
            throw new IllegalStateException("导出 Parquet 失败: " + e.getMessage(), e);
        }
    }

    /**
     * 使用无状态内存 DuckDB（jdbc:duckdb:）并发直读本地/共享存储/S3 Parquet 文件。
     */
    public List<Map<String, Object>> queryParquetStateless(String parquetGlobPath, int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 10000);
        String safePath = parquetGlobPath.replace("'", "''");
        String sql = "SELECT * FROM read_parquet('" + safePath + "') LIMIT " + safeLimit;

        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb:");
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            ResultSetMetaData meta = rs.getMetaData();
            int cols = meta.getColumnCount();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= cols; i++) {
                    row.put(meta.getColumnLabel(i), rs.getObject(i));
                }
                rows.add(row);
            }
            return rows;
        } catch (Exception e) {
            throw new IllegalStateException("无状态读取 Parquet 失败: " + e.getMessage(), e);
        }
    }
}
