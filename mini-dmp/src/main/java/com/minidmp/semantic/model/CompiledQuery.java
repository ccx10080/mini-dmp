package com.minidmp.semantic.model;

import java.util.List;

public record CompiledQuery(
        String sql,
        String hitPreAgg,
        List<String> prunedJoins,
        List<String> warnings
) {
    public CompiledQuery(String sql, String hitPreAgg) {
        this(sql, hitPreAgg, List.of(), List.of());
    }
}
