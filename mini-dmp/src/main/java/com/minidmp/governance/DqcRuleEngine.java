package com.minidmp.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.minidmp.engine.DuckDbQueryEngine;
import com.minidmp.governance.model.DqcRuleRequest;
import com.minidmp.governance.quality.QualityOrchestratorService;
import com.minidmp.governance.quality.evaluator.FluctuationThresholdEvaluator;
import com.minidmp.governance.quality.evaluator.StaticThresholdEvaluator;
import com.minidmp.governance.quality.evaluator.StatisticalBaselineEvaluator;
import com.minidmp.governance.quality.executor.QualityExecutorRouter;
import com.minidmp.governance.quality.listener.WebhookQualityEventListener;
import com.minidmp.governance.quality.template.QualityRuleTemplateRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 数据质量校验引擎门面（向后兼容 Facade）：
 * 保留所有历史方法签名及 3 参构造器（兼容 DataIntegrationService / WorkflowDagEngine / EtlSyncJob / 单测），
 * 底层全部委托给基于 4 大正交 SPI 的 QualityOrchestratorService 执行。
 */
@Service
public class DqcRuleEngine {

    private final QualityOrchestratorService orchestrator;

    @Autowired
    public DqcRuleEngine(QualityOrchestratorService orchestrator) {
        this.orchestrator = orchestrator;
    }

    /** 兼容历史单测直接 new DqcRuleEngine(metaJdbc, duckDbQueryEngine, objectMapper) */
    public DqcRuleEngine(JdbcTemplate metaJdbc, DuckDbQueryEngine duckDbQueryEngine, ObjectMapper objectMapper) {
        this.orchestrator = new QualityOrchestratorService(
                metaJdbc,
                objectMapper,
                new QualityRuleTemplateRegistry(),
                new QualityExecutorRouter(duckDbQueryEngine, null),
                List.of(
                        new StaticThresholdEvaluator(),
                        new FluctuationThresholdEvaluator(),
                        new StatisticalBaselineEvaluator()
                ),
                List.of(new WebhookQualityEventListener(objectMapper))
        );
    }

    public List<Map<String, Object>> listTemplates() {
        return orchestrator.listTemplates();
    }

    public List<String> listExecutors() {
        return orchestrator.listExecutors();
    }

    public List<Map<String, Object>> listRules(Long tableId) {
        return orchestrator.listRules(tableId, null, null);
    }

    public List<Map<String, Object>> listRules(Long tableId, String dimension, Boolean enabledOnly) {
        return orchestrator.listRules(tableId, dimension, enabledOnly);
    }

    public Map<String, Object> createRule(DqcRuleRequest req) {
        return orchestrator.createRule(req);
    }

    public Map<String, Object> updateRule(Long ruleId, DqcRuleRequest req) {
        return orchestrator.updateRule(ruleId, req);
    }

    public Map<String, Object> toggleRule(Long ruleId, boolean enabled) {
        return orchestrator.toggleRule(ruleId, enabled);
    }

    public void deleteRule(Long ruleId) {
        orchestrator.deleteRule(ruleId);
    }

    public List<Map<String, Object>> listLogs(Long tableId, int limit) {
        return orchestrator.listLogs(tableId, limit);
    }

    public Map<String, Object> getLogSamples(Long logId) {
        return orchestrator.getLogSamples(logId);
    }

    public Map<String, Object> dryRunRule(DqcRuleRequest req, String bizDate) {
        return orchestrator.dryRunRule(req, bizDate);
    }

    public Map<String, Object> runSingleRule(Long ruleId, String bizDate) {
        return orchestrator.runSingleRule(ruleId, bizDate);
    }

    public List<Map<String, Object>> runRulesForTable(Long tableId) {
        return orchestrator.runRulesForTable(tableId, null, true);
    }

    public List<Map<String, Object>> runRulesForTable(Long tableId, String bizDate, boolean throwOnBlock) {
        return orchestrator.runRulesForTable(tableId, bizDate, throwOnBlock);
    }
}
