package com.minidmp.workflow;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 跨工作流 / 跨任务依赖管理服务：
 * - 支持声明上游 WORKFLOW / SYNC_TASK / JOB 及各自的有效时间窗口（分钟）
 * - 保存时执行自依赖、窗口合法性、上游存在性与跨工作流全图 DFS 环路检测
 * - 调度触发前检查所有上游最近一次 SUCCESS 是否落在有效时间窗口内
 */
@Service
public class WorkflowDependencyService {

    private static final Set<String> VALID_TYPES = Set.of("WORKFLOW", "SYNC_TASK", "JOB");

    private final JdbcTemplate metaJdbc;

    public WorkflowDependencyService(JdbcTemplate metaJdbc) {
        this.metaJdbc = metaJdbc;
    }

    public List<Map<String, Object>> listDependencies(String workflowCode) {
        List<Map<String, Object>> rows = metaJdbc.queryForList(
                "SELECT id, workflow_code, upstream_type, upstream_code, window_minutes, enabled, created_at " +
                "FROM dmp_workflow_dependency WHERE workflow_code = ? ORDER BY id ASC",
                workflowCode);
        return rows.stream().map(r -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", r.get("id"));
            out.put("workflowCode", r.get("workflow_code"));
            out.put("upstreamType", r.get("upstream_type"));
            out.put("upstreamCode", r.get("upstream_code"));
            out.put("windowMinutes", r.get("window_minutes"));
            out.put("enabled", Boolean.TRUE.equals(r.get("enabled")));
            out.put("createdAt", r.get("created_at"));
            return out;
        }).toList();
    }

    @Transactional
    public List<Map<String, Object>> saveDependencies(String workflowCode, List<Map<String, Object>> items) {
        String wf = str(workflowCode);
        if (wf.isBlank()) {
            throw new IllegalArgumentException("workflowCode 不能为空");
        }
        Long wfCnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_workflow WHERE workflow_code = ?", Long.class, wf);
        if (wfCnt == null || wfCnt == 0) {
            throw new IllegalArgumentException("工作流不存在: " + wf);
        }

        List<Map<String, Object>> normalized = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (items != null) {
            for (Map<String, Object> raw : items) {
                String upstreamType = str(raw.get("upstreamType")).toUpperCase();
                if (upstreamType.isBlank()) upstreamType = "WORKFLOW";
                if (!VALID_TYPES.contains(upstreamType)) {
                    throw new IllegalArgumentException("不支持的上游类型: " + upstreamType);
                }
                String upstreamCode = str(raw.get("upstreamCode"));
                if (upstreamCode.isBlank()) {
                    throw new IllegalArgumentException("上游任务编码 upstreamCode 不能为空");
                }
                if ("WORKFLOW".equals(upstreamType) && wf.equals(upstreamCode)) {
                    throw new IllegalArgumentException("工作流不能依赖自身: " + wf);
                }
                int windowMinutes = raw.get("windowMinutes") instanceof Number n ? n.intValue() : 1440;
                if (windowMinutes <= 0 || windowMinutes > 43200) {
                    throw new IllegalArgumentException("有效时间窗口 windowMinutes 必须在 1~43200 分钟之间");
                }
                boolean enabled = !Boolean.FALSE.equals(raw.get("enabled"));
                String dedupKey = upstreamType + ":" + upstreamCode;
                if (!seen.add(dedupKey)) {
                    throw new IllegalArgumentException("存在重复的上游依赖配置: " + dedupKey);
                }
                validateUpstreamExists(upstreamType, upstreamCode);

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("upstreamType", upstreamType);
                item.put("upstreamCode", upstreamCode);
                item.put("windowMinutes", windowMinutes);
                item.put("enabled", enabled);
                normalized.add(item);
            }
        }

        validateNoCrossWorkflowCycle(wf, normalized);

        metaJdbc.update("DELETE FROM dmp_workflow_dependency WHERE workflow_code = ?", wf);
        for (Map<String, Object> item : normalized) {
            metaJdbc.update(
                    "INSERT INTO dmp_workflow_dependency (workflow_code, upstream_type, upstream_code, window_minutes, enabled) " +
                    "VALUES (?, ?, ?, ?, ?)",
                    wf, item.get("upstreamType"), item.get("upstreamCode"), item.get("windowMinutes"), item.get("enabled"));
        }
        return listDependencies(wf);
    }

    /**
     * 检查指定工作流的全部启用上游依赖。返回未满足的依赖描述列表；返回空列表表示全部满足。
     */
    public List<String> checkUnmetDependencies(String workflowCode) {
        List<Map<String, Object>> deps = metaJdbc.queryForList(
                "SELECT upstream_type, upstream_code, window_minutes FROM dmp_workflow_dependency " +
                "WHERE workflow_code = ? AND enabled = TRUE ORDER BY id ASC",
                workflowCode);
        if (deps.isEmpty()) {
            return List.of();
        }
        List<String> unmet = new ArrayList<>();
        Instant now = Instant.now();
        for (Map<String, Object> d : deps) {
            String type = str(d.get("upstream_type")).toUpperCase();
            String code = str(d.get("upstream_code"));
            int windowMin = d.get("window_minutes") instanceof Number n ? Math.max(1, n.intValue()) : 1440;
            Timestamp since = Timestamp.from(now.minus(windowMin, ChronoUnit.MINUTES));
            if (!hasRecentSuccess(type, code, since)) {
                unmet.add(type + ":" + code + " (近" + windowMin + "分钟无成功记录)");
            }
        }
        return unmet;
    }

    private boolean hasRecentSuccess(String type, String code, Timestamp since) {
        String sql = switch (type) {
            case "SYNC_TASK" -> "SELECT COUNT(*) FROM dmp_sync_execution_log WHERE task_code = ? AND status = 'SUCCESS' AND executed_at >= ?";
            case "JOB" -> "SELECT COUNT(*) FROM dmp_job_execution_log WHERE job_name = ? AND status = 'SUCCESS' AND finished_at >= ?";
            default -> "SELECT COUNT(*) FROM dmp_workflow_instance WHERE workflow_code = ? AND status = 'SUCCESS' AND finished_at >= ?";
        };
        Long cnt = metaJdbc.queryForObject(sql, Long.class, code, since);
        return cnt != null && cnt > 0;
    }

    private void validateUpstreamExists(String upstreamType, String upstreamCode) {
        if ("WORKFLOW".equals(upstreamType)) {
            Long cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_workflow WHERE workflow_code = ?", Long.class, upstreamCode);
            if (cnt == null || cnt == 0) {
                throw new IllegalArgumentException("上游工作流不存在: " + upstreamCode);
            }
        } else if ("SYNC_TASK".equals(upstreamType)) {
            Long cnt = metaJdbc.queryForObject("SELECT COUNT(*) FROM dmp_sync_task WHERE task_code = ?", Long.class, upstreamCode);
            if (cnt == null || cnt == 0) {
                throw new IllegalArgumentException("上游同步任务不存在: " + upstreamCode);
            }
        }
    }

    /**
     * 跨工作流依赖全图环路检测（A -> B -> C -> A）。
     */
    private void validateNoCrossWorkflowCycle(String targetWorkflow, List<Map<String, Object>> newItems) {
        Map<String, List<String>> graph = new HashMap<>();
        List<Map<String, Object>> existing = metaJdbc.queryForList(
                "SELECT workflow_code, upstream_code FROM dmp_workflow_dependency " +
                "WHERE upstream_type = 'WORKFLOW' AND enabled = TRUE AND workflow_code <> ?",
                targetWorkflow);
        for (Map<String, Object> row : existing) {
            String downstream = str(row.get("workflow_code"));
            String upstream = str(row.get("upstream_code"));
            graph.computeIfAbsent(downstream, k -> new ArrayList<>()).add(upstream);
        }
        List<String> targetUpstreams = new ArrayList<>();
        for (Map<String, Object> item : newItems) {
            if ("WORKFLOW".equals(item.get("upstreamType")) && Boolean.TRUE.equals(item.get("enabled"))) {
                targetUpstreams.add(str(item.get("upstreamCode")));
            }
        }
        graph.put(targetWorkflow, targetUpstreams);

        // DFS 检查从 targetWorkflow 出发是否能回到 targetWorkflow
        Set<String> visited = new HashSet<>();
        if (canReach(targetWorkflow, targetWorkflow, graph, visited)) {
            throw new IllegalArgumentException("检测到跨工作流循环依赖，请检查上游依赖链路");
        }
    }

    private boolean canReach(String curr, String goal, Map<String, List<String>> graph, Set<String> visited) {
        for (String next : graph.getOrDefault(curr, List.of())) {
            if (next.equals(goal)) {
                return true;
            }
            if (visited.add(next) && canReach(next, goal, graph, visited)) {
                return true;
            }
        }
        return false;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
