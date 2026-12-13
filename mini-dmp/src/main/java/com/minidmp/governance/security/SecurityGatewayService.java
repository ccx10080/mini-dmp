package com.minidmp.governance.security;

import com.minidmp.governance.security.grant.SecurityTempGrantService;
import com.minidmp.governance.security.masking.MaskingStrategyRegistry;
import com.minidmp.governance.security.spi.AccessPolicyEvaluator;
import com.minidmp.governance.security.spi.DataMaskingStrategy;
import com.minidmp.governance.security.spi.SecurityAuditSink;
import com.minidmp.governance.security.spi.SecurityContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 统一数据安全网关服务（PDP/PEP 核心编排器）：
 * - 统一管理 RLS/CLS 策略全生命周期（CRUD + 编辑 + 启停 + 优先级）；
 * - 提供双模脱敏能力：
 *   1) SQL 编译期下推（语义层多方言改写，修复跨表同名列串表缺陷）；
 *   2) Java 结果集后置脱敏（即席 SQL 工作台、外部异构 JDBC 数据源、开放 API 统一拦截出口）。
 */
@Service
public class SecurityGatewayService {

    private static final Logger log = LoggerFactory.getLogger(SecurityGatewayService.class);
    private static final Pattern TABLE_REF_PATTERN = Pattern.compile(
            "(?i)\\b(?:FROM|JOIN)\\s+([a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)?)");

    private final JdbcTemplate metaJdbc;
    private final MaskingStrategyRegistry maskingRegistry;
    private final AccessPolicyEvaluator policyEvaluator;
    private final List<SecurityAuditSink> auditSinks;
    private final SecurityTempGrantService tempGrantService;
    private volatile boolean schemaInitialized = false;

    public SecurityGatewayService(JdbcTemplate metaJdbc,
                                  MaskingStrategyRegistry maskingRegistry,
                                  AccessPolicyEvaluator policyEvaluator,
                                  List<SecurityAuditSink> auditSinks) {
        this(metaJdbc, maskingRegistry, policyEvaluator, auditSinks, null);
    }

    @Autowired
    public SecurityGatewayService(JdbcTemplate metaJdbc,
                                  MaskingStrategyRegistry maskingRegistry,
                                  AccessPolicyEvaluator policyEvaluator,
                                  @Autowired(required = false) List<SecurityAuditSink> auditSinks,
                                  @Autowired(required = false) SecurityTempGrantService tempGrantService) {
        this.metaJdbc = metaJdbc;
        this.maskingRegistry = maskingRegistry;
        this.policyEvaluator = policyEvaluator;
        this.auditSinks = auditSinks == null ? List.of() : auditSinks;
        this.tempGrantService = tempGrantService;
    }

    public void ensureSchema() {
        if (schemaInitialized) return;
        synchronized (this) {
            if (schemaInitialized) return;
            tryAlter("ALTER TABLE dmp_security_policy ADD COLUMN IF NOT EXISTS priority INT DEFAULT 100");
            tryAlter("ALTER TABLE dmp_security_policy ADD COLUMN IF NOT EXISTS description VARCHAR(256)");
            tryAlter("ALTER TABLE dmp_security_policy ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP");
            tryAlter("ALTER TABLE dmp_row_level_policy ADD COLUMN IF NOT EXISTS description VARCHAR(256)");
            tryAlter("ALTER TABLE dmp_row_level_policy ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP");
            schemaInitialized = true;
        }
    }

    private void tryAlter(String ddl) {
        try {
            metaJdbc.execute(ddl);
        } catch (Exception ignored) {
        }
    }

    public List<Map<String, Object>> listMaskingStrategies() {
        return maskingRegistry.listMetadata();
    }

    // ==================== RLS 策略管理 ====================

    public List<Map<String, Object>> listRlsPolicies(String modelCode) {
        ensureSchema();
        if (modelCode != null && !modelCode.isBlank()) {
            return metaJdbc.queryForList(
                    "SELECT * FROM dmp_row_level_policy WHERE model_code = ? ORDER BY priority ASC, id ASC",
                    modelCode.trim());
        }
        return metaJdbc.queryForList("SELECT * FROM dmp_row_level_policy ORDER BY priority ASC, id ASC");
    }

    public Map<String, Object> createRlsPolicy(String policyName, String modelCode, String roleCode,
                                               String filterExpr, Integer priority, String description) {
        ensureSchema();
        int prio = priority == null ? 100 : priority;
        metaJdbc.update(
                "INSERT INTO dmp_row_level_policy (policy_name, model_code, role_code, filter_expr, priority, description, enabled) " +
                "VALUES (?, ?, ?, ?, ?, ?, TRUE)",
                policyName.trim(), modelCode.trim(), roleCode.trim(), filterExpr.trim(), prio, trimOrNull(description));
        return metaJdbc.queryForMap("SELECT * FROM dmp_row_level_policy WHERE policy_name = ?", policyName.trim());
    }

    public Map<String, Object> updateRlsPolicy(Long id, String policyName, String modelCode, String roleCode,
                                               String filterExpr, Integer priority, String description, Boolean enabled) {
        ensureSchema();
        int prio = priority == null ? 100 : priority;
        boolean en = enabled == null || enabled;
        int updated = metaJdbc.update(
                "UPDATE dmp_row_level_policy SET policy_name = ?, model_code = ?, role_code = ?, filter_expr = ?, " +
                "priority = ?, description = ?, enabled = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                policyName.trim(), modelCode.trim(), roleCode.trim(), filterExpr.trim(), prio, trimOrNull(description), en, id);
        if (updated == 0) {
            throw new IllegalArgumentException("未找到指定的 RLS 策略: id=" + id);
        }
        return metaJdbc.queryForMap("SELECT * FROM dmp_row_level_policy WHERE id = ?", id);
    }

    public Map<String, Object> toggleRlsPolicy(Long id, boolean enabled) {
        ensureSchema();
        int updated = metaJdbc.update(
                "UPDATE dmp_row_level_policy SET enabled = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                enabled, id);
        if (updated == 0) {
            throw new IllegalArgumentException("未找到指定的 RLS 策略: id=" + id);
        }
        return metaJdbc.queryForMap("SELECT * FROM dmp_row_level_policy WHERE id = ?", id);
    }

    public void deleteRlsPolicy(Long id) {
        ensureSchema();
        metaJdbc.update("DELETE FROM dmp_row_level_policy WHERE id = ?", id);
    }

    // ==================== CLS 策略管理 ====================

    public List<Map<String, Object>> listClsPolicies() {
        ensureSchema();
        return metaJdbc.queryForList("""
                SELECT p.*, c.column_name AS bound_column_name,
                       CONCAT(COALESCE(t.schema_name, ''), CASE WHEN t.schema_name IS NOT NULL AND t.schema_name <> '' THEN '.' ELSE '' END, COALESCE(t.table_name, '')) AS bound_table_name
                FROM dmp_security_policy p
                LEFT JOIN dmp_column_asset c ON p.column_id = c.id
                LEFT JOIN dmp_table_asset t ON c.table_id = t.id
                ORDER BY COALESCE(p.priority, 100) ASC, p.id ASC
                """);
    }

    public Map<String, Object> createClsPolicy(String policyName, String targetLevel, Long columnId,
                                               String roleCode, String maskStrategy, String maskExpr,
                                               Integer priority, String description) {
        ensureSchema();
        int prio = priority == null ? 100 : priority;
        metaJdbc.update(
                "INSERT INTO dmp_security_policy (policy_name, target_level, column_id, role_code, mask_strategy, mask_expr, priority, description, enabled) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE)",
                policyName.trim(), trimOrNull(targetLevel), columnId, roleCode.trim(),
                maskStrategy.trim().toUpperCase(Locale.ROOT), trimOrNull(maskExpr), prio, trimOrNull(description));
        return metaJdbc.queryForMap("SELECT * FROM dmp_security_policy WHERE policy_name = ?", policyName.trim());
    }

    public Map<String, Object> updateClsPolicy(Long id, String policyName, String targetLevel, Long columnId,
                                               String roleCode, String maskStrategy, String maskExpr,
                                               Integer priority, String description, Boolean enabled) {
        ensureSchema();
        int prio = priority == null ? 100 : priority;
        boolean en = enabled == null || enabled;
        int updated = metaJdbc.update(
                "UPDATE dmp_security_policy SET policy_name = ?, target_level = ?, column_id = ?, role_code = ?, " +
                "mask_strategy = ?, mask_expr = ?, priority = ?, description = ?, enabled = ?, updated_at = CURRENT_TIMESTAMP " +
                "WHERE id = ?",
                policyName.trim(), trimOrNull(targetLevel), columnId, roleCode.trim(),
                maskStrategy.trim().toUpperCase(Locale.ROOT), trimOrNull(maskExpr), prio, trimOrNull(description), en, id);
        if (updated == 0) {
            throw new IllegalArgumentException("未找到指定的 CLS 策略: id=" + id);
        }
        return metaJdbc.queryForMap("SELECT * FROM dmp_security_policy WHERE id = ?", id);
    }

    public Map<String, Object> toggleClsPolicy(Long id, boolean enabled) {
        ensureSchema();
        int updated = metaJdbc.update(
                "UPDATE dmp_security_policy SET enabled = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                enabled, id);
        if (updated == 0) {
            throw new IllegalArgumentException("未找到指定的 CLS 策略: id=" + id);
        }
        return metaJdbc.queryForMap("SELECT * FROM dmp_security_policy WHERE id = ?", id);
    }

    public void deleteClsPolicy(Long id) {
        ensureSchema();
        metaJdbc.update("DELETE FROM dmp_security_policy WHERE id = ?", id);
    }

    // ==================== 模式 1：SQL 编译期下推（语义层 PDP） ====================

    public List<String> resolveRlsPredicates(String modelCode, SecurityContext ctx) {
        ensureSchema();
        if (ctx == null || !ctx.hasRoles() || modelCode == null || modelCode.isBlank()) {
            return List.of();
        }
        List<Map<String, Object>> policies = metaJdbc.queryForList(
                "SELECT * FROM dmp_row_level_policy WHERE model_code = ? AND enabled = TRUE ORDER BY priority ASC, id ASC",
                modelCode.trim());
        return policyEvaluator.resolveRlsPredicates(ctx, modelCode.trim(), policies);
    }

    public String applyColumnMasking(String modelCode, String dimCode, String rawSqlExpr,
                                     SecurityContext ctx, String dialect) {
        ensureSchema();
        if (ctx == null || !ctx.hasRoles()) {
            return rawSqlExpr;
        }
        String physicalCol = rawSqlExpr.contains(".")
                ? rawSqlExpr.substring(rawSqlExpr.lastIndexOf('.') + 1).trim()
                : dimCode;

        // 若主体持有有效 TTL 明文豁免授权（未到期且未吊销），直接放行
        if (tempGrantService != null && tempGrantService.hasActiveUnmaskGrant(ctx, modelCode, physicalCol)) {
            return rawSqlExpr;
        }

        // 优先限定在模型关联的主表 / Join 表作用域内查找列元信息，避免同名列跨表串表
        ColumnMeta colMeta = resolveColumnMetaForModel(modelCode, physicalCol);
        List<Map<String, Object>> policies = loadEnabledClsPolicies();

        Optional<AccessPolicyEvaluator.MaskDecision> decision = policyEvaluator.resolveColumnMask(
                ctx, colMeta.columnId(), physicalCol, colMeta.securityLevel(), policies);
        if (decision.isEmpty()) {
            return rawSqlExpr;
        }
        DataMaskingStrategy strategy = maskingRegistry.resolve(decision.get().strategyCode());
        return strategy.rewriteSql(rawSqlExpr, dialect == null ? "duckdb" : dialect, decision.get().customExpr());
    }

    // ==================== 模式 2：Java 结果集后置脱敏（全数据出口 PEP） ====================

    /**
     * 对任意查询返回的结果集执行 Java 后置脱敏（适用于即席 SQL 工作台、外部异构 JDBC 数据源、开放 API 等）。
     */
    public ResultMaskOutcome maskResultSet(SecurityContext ctx,
                                           String datasourceCode,
                                           String sql,
                                           List<Map<String, Object>> rows) {
        ensureSchema();
        if (ctx == null || !ctx.hasRoles() || rows == null || rows.isEmpty()) {
            return new ResultMaskOutcome(rows == null ? List.of() : rows, List.of(), Map.of());
        }

        List<Map<String, Object>> policies = loadEnabledClsPolicies();
        if (policies.isEmpty()) {
            return new ResultMaskOutcome(rows, List.of(), Map.of());
        }

        // 1. 从 SQL 提取引用的物理表名，并加载其列敏感等级与 column_id 映射
        Set<String> referencedTables = extractTableRefs(sql);
        Map<String, ColumnMeta> colMetaMap = loadColumnMetaForTables(referencedTables);

        // 2. 为结果集每一列裁决最终脱敏策略（优先检查 TTL 临时明文授权豁免）
        Set<String> resultCols = rows.get(0).keySet();
        Map<String, AccessPolicyEvaluator.MaskDecision> decisionsByCol = new LinkedHashMap<>();
        for (String col : resultCols) {
            if (tempGrantService != null && isGrantedByAnyTable(ctx, referencedTables, col)) {
                continue;
            }
            String lower = col.toLowerCase(Locale.ROOT);
            ColumnMeta meta = colMetaMap.get(lower);
            if (meta == null) {
                meta = lookupGlobalColumnMeta(lower);
            }
            Optional<AccessPolicyEvaluator.MaskDecision> dec = policyEvaluator.resolveColumnMask(
                    ctx, meta.columnId(), col, meta.securityLevel(), policies);
            dec.ifPresent(d -> decisionsByCol.put(col, d));
        }

        if (decisionsByCol.isEmpty()) {
            notifyAudit(ctx, datasourceCode, String.join(",", referencedTables), List.of(), rows.size(), sql);
            return new ResultMaskOutcome(rows, List.of(), Map.of());
        }

        // 3. 逐行应用 Java 后置脱敏（生成新 Map 列表，不污染原只读对象）
        List<Map<String, Object>> maskedRows = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            for (Map.Entry<String, AccessPolicyEvaluator.MaskDecision> entry : decisionsByCol.entrySet()) {
                String col = entry.getKey();
                AccessPolicyEvaluator.MaskDecision d = entry.getValue();
                DataMaskingStrategy strategy = maskingRegistry.resolve(d.strategyCode());
                copy.put(col, strategy.maskValue(copy.get(col), d.customExpr()));
            }
            maskedRows.add(copy);
        }

        List<String> maskedCols = new ArrayList<>(decisionsByCol.keySet());
        Map<String, String> appliedSummary = new LinkedHashMap<>();
        decisionsByCol.forEach((col, d) -> appliedSummary.put(col, d.strategyCode() + " (" + d.policyName() + ")"));

        notifyAudit(ctx, datasourceCode, String.join(",", referencedTables), maskedCols, maskedRows.size(), sql);
        return new ResultMaskOutcome(maskedRows, maskedCols, appliedSummary);
    }

    private List<Map<String, Object>> loadEnabledClsPolicies() {
        return metaJdbc.queryForList("""
                SELECT p.id, p.policy_name, p.target_level, p.column_id, p.role_code,
                       p.mask_strategy, p.mask_expr, COALESCE(p.priority, 100) AS priority,
                       p.enabled, c.column_name AS bound_column_name
                FROM dmp_security_policy p
                LEFT JOIN dmp_column_asset c ON p.column_id = c.id
                WHERE p.enabled = TRUE
                ORDER BY COALESCE(p.priority, 100) ASC, p.id ASC
                """);
    }

    private ColumnMeta resolveColumnMetaForModel(String modelCode, String physicalCol) {
        if (physicalCol == null || physicalCol.isBlank()) {
            return ColumnMeta.EMPTY;
        }
        String lowerCol = physicalCol.trim().toLowerCase(Locale.ROOT);
        // 1. 优先限定在当前语义模型的主表作用域内查找（彻底避免跨表同名列串表）
        if (modelCode != null && !modelCode.isBlank()) {
            try {
                List<Map<String, Object>> rows = metaJdbc.queryForList("""
                        SELECT c.id, c.security_level
                        FROM dmp_semantic_model m
                        JOIN dmp_column_asset c ON c.table_id = m.primary_table_id
                        WHERE m.model_code = ? AND LOWER(c.column_name) = ?
                        LIMIT 1
                        """, modelCode.trim(), lowerCol);
                if (!rows.isEmpty()) {
                    return toColumnMeta(rows.get(0));
                }
            } catch (Exception ignored) {
            }
        }
        // 2. 次选：若列来自维度 Join 表，则在已注册元数据列中按最高敏感级匹配
        return lookupGlobalColumnMeta(lowerCol);
    }

    private Map<String, ColumnMeta> loadColumnMetaForTables(Set<String> tableRefs) {
        Map<String, ColumnMeta> map = new LinkedHashMap<>();
        if (tableRefs == null || tableRefs.isEmpty()) return map;
        try {
            List<Map<String, Object>> allCols = metaJdbc.queryForList("""
                    SELECT c.id, c.column_name, c.security_level, t.schema_name, t.table_name
                    FROM dmp_column_asset c
                    JOIN dmp_table_asset t ON c.table_id = t.id
                    """);
            for (Map<String, Object> r : allCols) {
                String schema = str(r.get("schema_name")).toLowerCase(Locale.ROOT);
                String tbl = str(r.get("table_name")).toLowerCase(Locale.ROOT);
                String full = schema.isEmpty() ? tbl : (schema + "." + tbl);
                if (tableRefs.contains(full) || tableRefs.contains(tbl)) {
                    String colLower = str(r.get("column_name")).toLowerCase(Locale.ROOT);
                    map.putIfAbsent(colLower, toColumnMeta(r));
                }
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    private ColumnMeta lookupGlobalColumnMeta(String lowerCol) {
        try {
            List<Map<String, Object>> rows = metaJdbc.queryForList("""
                    SELECT id, security_level
                    FROM dmp_column_asset
                    WHERE LOWER(column_name) = ?
                    ORDER BY CASE UPPER(COALESCE(security_level, 'L1'))
                                 WHEN 'L4' THEN 4 WHEN 'L3' THEN 3 WHEN 'L2' THEN 2 ELSE 1 END DESC, id ASC
                    LIMIT 1
                    """, lowerCol);
            if (!rows.isEmpty()) {
                return toColumnMeta(rows.get(0));
            }
        } catch (Exception ignored) {
        }
        return ColumnMeta.EMPTY;
    }

    private boolean isGrantedByAnyTable(SecurityContext ctx, Set<String> referencedTables, String col) {
        if (referencedTables == null || referencedTables.isEmpty()) {
            return tempGrantService.hasActiveUnmaskGrant(ctx, "*", col);
        }
        for (String tbl : referencedTables) {
            if (tempGrantService.hasActiveUnmaskGrant(ctx, tbl, col)) {
                return true;
            }
        }
        return false;
    }

    private Set<String> extractTableRefs(String sql) {
        Set<String> refs = new LinkedHashSet<>();
        if (sql == null || sql.isBlank()) return refs;
        Matcher m = TABLE_REF_PATTERN.matcher(sql);
        while (m.find()) {
            String ref = m.group(1);
            if (ref != null && !ref.isBlank()) {
                refs.add(ref.trim().toLowerCase(Locale.ROOT));
            }
        }
        return refs;
    }

    private void notifyAudit(SecurityContext ctx, String dsCode, String resource,
                             List<String> maskedCols, int rowCount, String sql) {
        if (auditSinks.isEmpty()) return;
        String snippet = sql == null ? "" : (sql.length() > 300 ? sql.substring(0, 300) : sql);
        SecurityAuditSink.SecurityAuditEvent evt = new SecurityAuditSink.SecurityAuditEvent(
                ctx.userId(), ctx.roles(), ctx.channel(), dsCode, resource, maskedCols, rowCount, snippet);
        for (SecurityAuditSink sink : auditSinks) {
            try {
                sink.record(evt);
            } catch (Exception e) {
                log.debug("SecurityAuditSink [{}] failed: {}", sink.name(), e.getMessage());
            }
        }
    }

    private ColumnMeta toColumnMeta(Map<String, Object> r) {
        Long id = r.get("id") instanceof Number n ? n.longValue() : null;
        String lvl = str(r.get("security_level"));
        return new ColumnMeta(id, lvl.isEmpty() ? "L1" : lvl.toUpperCase(Locale.ROOT));
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private String trimOrNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private record ColumnMeta(Long columnId, String securityLevel) {
        static final ColumnMeta EMPTY = new ColumnMeta(null, "L1");
    }

    public record ResultMaskOutcome(
            List<Map<String, Object>> rows,
            List<String> maskedColumns,
            Map<String, String> appliedPolicies
    ) {}
}
