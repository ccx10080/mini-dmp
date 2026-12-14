package com.minidmp.etl;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 流批一体统一数据记录：在业务字段 Map 之外携带 RowKind 变更语义、位点与事件时间戳。
 */
public record DataRecord(
        RowKind kind,
        Map<String, Object> fields,
        String offset,
        long eventTimeMs
) {
    public DataRecord {
        kind = kind == null ? RowKind.INSERT : kind;
        fields = fields == null ? new LinkedHashMap<>() : fields;
        offset = offset == null ? "" : offset;
        if (eventTimeMs <= 0) {
            eventTimeMs = System.currentTimeMillis();
        }
    }

    public static DataRecord insert(Map<String, Object> fields) {
        return new DataRecord(RowKind.INSERT, fields, "", System.currentTimeMillis());
    }

    public static DataRecord of(RowKind kind, Map<String, Object> fields, String offset) {
        return new DataRecord(kind, fields, offset, System.currentTimeMillis());
    }

    public DataRecord withFields(Map<String, Object> newFields) {
        return new DataRecord(this.kind, newFields, this.offset, this.eventTimeMs);
    }

    public DataRecord copy() {
        return new DataRecord(this.kind, new LinkedHashMap<>(this.fields), this.offset, this.eventTimeMs);
    }
}
