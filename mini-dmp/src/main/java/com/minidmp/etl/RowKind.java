package com.minidmp.etl;

/**
 * 流批一体统一行级变更语义（对标 Flink RowKind / DataY FlowFile Changelog 标记）：
 * - 批处理读取默认产出 INSERT (+I)
 * - CDC / 流式事件按源端变更日志分别标记 INSERT / UPDATE_BEFORE / UPDATE_AFTER / DELETE
 */
public enum RowKind {
    INSERT("+I"),
    UPDATE_BEFORE("-U"),
    UPDATE_AFTER("+U"),
    DELETE("-D");

    private final String shortSymbol;

    RowKind(String shortSymbol) {
        this.shortSymbol = shortSymbol;
    }

    public String shortSymbol() {
        return shortSymbol;
    }

    public boolean isDelete() {
        return this == DELETE;
    }

    public boolean isRetract() {
        return this == UPDATE_BEFORE || this == DELETE;
    }

    public boolean isUpsert() {
        return this == INSERT || this == UPDATE_AFTER;
    }

    public static RowKind fromCdcOp(String opType) {
        if (opType == null || opType.isBlank()) {
            return INSERT;
        }
        return switch (opType.trim().toUpperCase()) {
            case "DELETE", "D", "-D" -> DELETE;
            case "UPDATE_BEFORE", "UB", "-U" -> UPDATE_BEFORE;
            case "UPDATE", "UPDATE_AFTER", "U", "+U", "UPSERT" -> UPDATE_AFTER;
            default -> INSERT;
        };
    }
}
