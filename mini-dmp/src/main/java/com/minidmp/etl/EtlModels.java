package com.minidmp.etl;

import java.util.List;
import java.util.Map;

/**
 * Kettle 风格可视化 ETL（Transform）核心数据模型。
 */
public final class EtlModels {

    private EtlModels() {}

    public record FieldMeta(String name, String type, String sourceStep) {}

    public record NodeSchema(List<FieldMeta> inputFields, List<FieldMeta> outputFields) {}

    public record StepMetrics(
            String stepId,
            String stepName,
            String stepType,
            long readRows,
            long writtenRows,
            long rejectedRows,
            long errorRows,
            long rowsPerSec,
            String status,
            String message
    ) {}

    public record PreviewResult(
            String stepId,
            String stepName,
            List<String> columns,
            List<Map<String, Object>> rows,
            int totalPreviewed
    ) {}
}
