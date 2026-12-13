package com.minidmp.report.spi;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * SPI 5：报表模板与不可变发布版本持久化扩展点。
 */
public interface ReportRepository {

    List<Map<String, Object>> listAll(String keyword, String status);

    Optional<Map<String, Object>> findById(String reportId);

    Optional<Map<String, Object>> findPublishedByShortCode(String shortCode);

    Map<String, Object> saveDraft(Map<String, Object> payload, String operator);

    Map<String, Object> publishVersion(String reportId, String changeLog, String operator);

    List<Map<String, Object>> listVersions(String reportId);

    Map<String, Object> rollbackToVersion(String reportId, int versionNo, String operator);

    boolean deleteById(String reportId);

    void recordExecLog(String traceId, String reportId, Integer versionNo, String accessMode,
                       String viewerUserId, String viewerRole, String paramsJson,
                       int totalRows, int totalCols, long durationMs, String status, String errorMessage);

    List<Map<String, Object>> listExecLogs(String reportId, int limit);
}
