package com.minidmp.etl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 流批一体统一微批数据帧（对标 DataY FlowFile）：
 * 封装数据记录列表、Schema 元数据、位点快照（CheckpointOffset）以及批/流边界信号（endOfStream）。
 */
public record DataBatch(
        long seq,
        String sourceStepId,
        List<DataRecord> records,
        Map<String, String> schema,
        String checkpointOffset,
        boolean endOfStream,
        long createdAtMs
) {
    private static final AtomicLong SEQ_GEN = new AtomicLong(0);

    public DataBatch {
        sourceStepId = sourceStepId == null ? "" : sourceStepId;
        records = records == null ? List.of() : records;
        schema = schema == null ? Map.of() : schema;
        checkpointOffset = checkpointOffset == null ? "" : checkpointOffset;
        if (createdAtMs <= 0) {
            createdAtMs = System.currentTimeMillis();
        }
    }

    public static DataBatch of(String sourceStepId, List<DataRecord> records, String checkpointOffset) {
        return new DataBatch(
                SEQ_GEN.incrementAndGet(),
                sourceStepId,
                records,
                inferSchema(records),
                checkpointOffset,
                false,
                System.currentTimeMillis());
    }

    public static DataBatch fromLegacyRows(String sourceStepId, List<Map<String, Object>> rows, String checkpointOffset) {
        List<DataRecord> recs = new ArrayList<>(rows.size());
        long now = System.currentTimeMillis();
        for (Map<String, Object> r : rows) {
            recs.add(new DataRecord(RowKind.INSERT, r, checkpointOffset, now));
        }
        return new DataBatch(
                SEQ_GEN.incrementAndGet(),
                sourceStepId,
                recs,
                inferSchema(recs),
                checkpointOffset,
                false,
                now);
    }

    public static DataBatch eof(String sourceStepId, String lastCheckpointOffset) {
        return new DataBatch(
                SEQ_GEN.incrementAndGet(),
                sourceStepId,
                List.of(),
                Map.of(),
                lastCheckpointOffset,
                true,
                System.currentTimeMillis());
    }

    public int size() {
        return records.size();
    }

    public boolean isEmpty() {
        return records.isEmpty();
    }

    public List<Map<String, Object>> toLegacyRows() {
        List<Map<String, Object>> out = new ArrayList<>(records.size());
        for (DataRecord rec : records) {
            out.add(rec.fields());
        }
        return out;
    }

    public boolean hasChangelogOps() {
        for (DataRecord rec : records) {
            if (rec.kind() != RowKind.INSERT) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, String> inferSchema(List<DataRecord> records) {
        if (records == null || records.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> schema = new LinkedHashMap<>();
        for (DataRecord rec : records) {
            if (rec.fields().isEmpty()) continue;
            for (Map.Entry<String, Object> e : rec.fields().entrySet()) {
                schema.putIfAbsent(e.getKey(), inferType(e.getValue()));
            }
            if (!rec.kind().isDelete()) {
                break;
            }
        }
        return schema;
    }

    private static String inferType(Object sample) {
        if (sample instanceof Integer || sample instanceof Long) return "BIGINT";
        if (sample instanceof Float || sample instanceof Double || sample instanceof java.math.BigDecimal) return "DOUBLE";
        if (sample instanceof Boolean) return "BOOLEAN";
        if (sample instanceof java.sql.Date || sample instanceof java.time.LocalDate) return "DATE";
        if (sample instanceof java.sql.Timestamp || sample instanceof java.time.LocalDateTime) return "TIMESTAMP";
        return "VARCHAR";
    }
}
