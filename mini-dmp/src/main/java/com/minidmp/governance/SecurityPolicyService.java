package com.minidmp.governance;

import com.minidmp.governance.security.SecurityGatewayService;
import com.minidmp.governance.security.evaluator.DefaultAccessPolicyEvaluator;
import com.minidmp.governance.security.masking.MaskingStrategyRegistry;
import com.minidmp.governance.security.spi.SecurityContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 安全与权限策略门面服务（向后兼容 Facade）：
 * 统一委托底层 PDP/PEP 网关 {@link SecurityGatewayService}，对外保持原有语义层/控制器调用签名不变，
 * 同时扩展 RLS/CLS 编辑、启停、脱敏算法注册表与 Java 结果集后置脱敏能力。
 */
@Service
public class SecurityPolicyService {

    private final SecurityGatewayService gatewayService;

    @Autowired
    public SecurityPolicyService(SecurityGatewayService gatewayService) {
        this.gatewayService = gatewayService;
    }

    /**
     * 兼容早期单元测试直接通过 JdbcTemplate 构造的用法。
     */
    public SecurityPolicyService(JdbcTemplate metaJdbc) {
        MaskingStrategyRegistry registry = new MaskingStrategyRegistry();
        DefaultAccessPolicyEvaluator evaluator = new DefaultAccessPolicyEvaluator(registry);
        this.gatewayService = new SecurityGatewayService(metaJdbc, registry, evaluator, List.of());
    }

    public List<Map<String, Object>> listMaskingStrategies() {
        return gatewayService.listMaskingStrategies();
    }

    // ==================== RLS 策略管理 ====================

    public List<Map<String, Object>> listRlsPolicies(String modelCode) {
        return gatewayService.listRlsPolicies(modelCode);
    }

    public Map<String, Object> createRlsPolicy(String policyName, String modelCode, String roleCode,
                                               String filterExpr, Integer priority) {
        return gatewayService.createRlsPolicy(policyName, modelCode, roleCode, filterExpr, priority, null);
    }

    public Map<String, Object> createRlsPolicy(String policyName, String modelCode, String roleCode,
                                               String filterExpr, Integer priority, String description) {
        return gatewayService.createRlsPolicy(policyName, modelCode, roleCode, filterExpr, priority, description);
    }

    public Map<String, Object> updateRlsPolicy(Long id, String policyName, String modelCode, String roleCode,
                                               String filterExpr, Integer priority, String description, Boolean enabled) {
        return gatewayService.updateRlsPolicy(id, policyName, modelCode, roleCode, filterExpr, priority, description, enabled);
    }

    public Map<String, Object> toggleRlsPolicy(Long id, boolean enabled) {
        return gatewayService.toggleRlsPolicy(id, enabled);
    }

    public void deleteRlsPolicy(Long id) {
        gatewayService.deleteRlsPolicy(id);
    }

    // ==================== CLS 策略管理 ====================

    public List<Map<String, Object>> listClsPolicies() {
        return gatewayService.listClsPolicies();
    }

    public Map<String, Object> createClsPolicy(String policyName, String targetLevel, Long columnId,
                                               String roleCode, String maskStrategy, String maskExpr) {
        return gatewayService.createClsPolicy(policyName, targetLevel, columnId, roleCode, maskStrategy, maskExpr, 100, null);
    }

    public Map<String, Object> createClsPolicy(String policyName, String targetLevel, Long columnId,
                                               String roleCode, String maskStrategy, String maskExpr,
                                               Integer priority, String description) {
        return gatewayService.createClsPolicy(policyName, targetLevel, columnId, roleCode, maskStrategy, maskExpr, priority, description);
    }

    public Map<String, Object> updateClsPolicy(Long id, String policyName, String targetLevel, Long columnId,
                                               String roleCode, String maskStrategy, String maskExpr,
                                               Integer priority, String description, Boolean enabled) {
        return gatewayService.updateClsPolicy(id, policyName, targetLevel, columnId, roleCode, maskStrategy, maskExpr, priority, description, enabled);
    }

    public Map<String, Object> toggleClsPolicy(Long id, boolean enabled) {
        return gatewayService.toggleClsPolicy(id, enabled);
    }

    public void deleteClsPolicy(Long id) {
        gatewayService.deleteClsPolicy(id);
    }

    // ==================== 语义层 SQL 编译期下推 ====================

    public List<String> resolveRlsPredicates(String modelCode, String userRole, Map<String, String> userAttrs) {
        SecurityContext ctx = SecurityContext.of(null, userRole, userAttrs, "SEMANTIC");
        return gatewayService.resolveRlsPredicates(modelCode, ctx);
    }

    public String applyColumnMasking(String modelCode, String dimCode, String rawSqlExpr, String userRole) {
        return applyColumnMasking(modelCode, dimCode, rawSqlExpr, userRole, "duckdb");
    }

    public String applyColumnMasking(String modelCode, String dimCode, String rawSqlExpr,
                                     String userRole, String dialect) {
        SecurityContext ctx = SecurityContext.of(null, userRole, null, "SEMANTIC");
        return gatewayService.applyColumnMasking(modelCode, dimCode, rawSqlExpr, ctx, dialect);
    }

    // ==================== 结果集后置脱敏（PEP 出口） ====================

    public SecurityGatewayService.ResultMaskOutcome maskResultSet(SecurityContext ctx,
                                                                  String datasourceCode,
                                                                  String sql,
                                                                  List<Map<String, Object>> rows) {
        return gatewayService.maskResultSet(ctx, datasourceCode, sql, rows);
    }
}
