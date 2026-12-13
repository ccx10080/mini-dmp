package com.minidmp.governance.security.spi;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 访问控制与多角色策略冲突裁决 SPI（RBAC + ABAC + 临时授权）。
 */
public interface AccessPolicyEvaluator {

    String name();

    /**
     * 裁决指定列最终生效的脱敏策略（返回 empty 表示无需脱敏/原样放行）。
     */
    Optional<MaskDecision> resolveColumnMask(SecurityContext ctx,
                                             Long columnId,
                                             String columnName,
                                             String securityLevel,
                                             List<Map<String, Object>> candidatePolicies);

    /**
     * 裁决指定模型生效的 RLS 行级过滤谓词列表（已替换 {{user.xxx}} 变量）。
     */
    List<String> resolveRlsPredicates(SecurityContext ctx,
                                      String modelCode,
                                      List<Map<String, Object>> candidatePolicies);

    record MaskDecision(
            String policyName,
            String roleCode,
            String strategyCode,
            String customExpr,
            String matchSource
    ) {}
}
