export interface ApiResponse<T = any> {
  code: string;
  message: string;
  trace_id?: string;
  data: T;
}

export function getActiveEnv(): string {
  const saved = localStorage.getItem('mini-dmp-env');
  return saved === 'DEV' || saved === 'TEST' || saved === 'PROD' ? saved : 'PROD';
}

const DEFAULT_TIMEOUT_MS = 30_000;
const LONG_TASK_TIMEOUT_MS = 120_000;

export async function apiRequest<T = any>(
  url: string,
  options: RequestInit = {},
  timeoutMs: number = DEFAULT_TIMEOUT_MS
): Promise<T> {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    'X-DMP-Env': getActiveEnv(),
    ...(options.headers as Record<string, string> | undefined),
  };

  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), timeoutMs);
  let resp: Response;
  try {
    resp = await fetch(url, { ...options, headers, signal: options.signal ?? controller.signal });
  } catch (err: any) {
    if (err?.name === 'AbortError') {
      throw new Error(`请求超时（${Math.round(timeoutMs / 1000)}s），请稍后重试或检查后端任务状态`);
    }
    throw err;
  } finally {
    window.clearTimeout(timer);
  }

  const text = await resp.text();
  let json: any;
  try {
    json = text ? JSON.parse(text) : {};
  } catch {
    throw new Error(`接口返回非 JSON 内容 (${resp.status})`);
  }

  if (!resp.ok || (json.code && json.code !== 'OK')) {
    const baseMsg = json.message || json.error || `请求失败 (${resp.status})`;
    const traceSuffix = json.trace_id ? ` [${json.trace_id}]` : '';
    throw new Error(`${baseMsg}${traceSuffix}`);
  }
  return json.data as T;
}

export const dmpApi = {
  listDatasources: () => apiRequest<{ items: any[] }>('/api/v1/datasources'),
  createDatasource: (body: any) => apiRequest('/api/v1/datasources', { method: 'POST', body: JSON.stringify(body) }),
  updateDatasource: (code: string, body: any) =>
    apiRequest(`/api/v1/datasources/${encodeURIComponent(code)}`, { method: 'PUT', body: JSON.stringify(body) }),
  updateDatasourceStatus: (code: string, status: 'active' | 'disabled') =>
    apiRequest(`/api/v1/datasources/${encodeURIComponent(code)}/status`, {
      method: 'PATCH',
      body: JSON.stringify({ status }),
    }),
  deleteDatasource: (code: string) =>
    apiRequest(`/api/v1/datasources/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  getDatasourceReferences: (code: string) =>
    apiRequest<{ count: number; items: any[] }>(`/api/v1/datasources/${encodeURIComponent(code)}/references`),
  probeAllDatasources: () => apiRequest<any>('/api/v1/datasources/probe-all', { method: 'POST' }),
  listDatasourceHealthHistory: (code: string, limit = 30) =>
    apiRequest<{ items: any[] }>(`/api/v1/datasources/${encodeURIComponent(code)}/health-history?limit=${limit}`),
  listJdbcPools: () =>
    apiRequest<{
      maxPools: number;
      poolCount: number;
      totalActive: number;
      totalIdle: number;
      totalConnections: number;
      totalAwaiting: number;
      items: any[];
    }>('/api/v1/datasources/pools'),
  evictJdbcPools: (body?: { code?: string; poolName?: string; jdbcUrl?: string }) =>
    apiRequest<{ evicted: number; remaining: number }>('/api/v1/datasources/pools/evict', {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  listJdbcDrivers: () =>
    apiRequest<{ driversDir: string; pluginJars: any[]; activeDrivers: any[] }>('/api/v1/datasources/drivers'),
  uploadJdbcDriver: async (file: File) => {
    const fd = new FormData();
    fd.append('file', file);
    const controller = new AbortController();
    const timer = window.setTimeout(() => controller.abort(), 60_000);
    let resp: Response;
    try {
      resp = await fetch('/api/v1/datasources/drivers/upload', {
        method: 'POST',
        headers: { 'X-DMP-Env': getActiveEnv() },
        body: fd,
        signal: controller.signal,
      });
    } catch (err: any) {
      if (err?.name === 'AbortError') {
        throw new Error('驱动上传超时（60s），请检查网络或文件大小');
      }
      throw err;
    } finally {
      window.clearTimeout(timer);
    }
    const text = await resp.text();
    let json: any;
    try {
      json = text ? JSON.parse(text) : {};
    } catch {
      throw new Error(`驱动上传接口返回非 JSON 内容 (${resp.status})`);
    }
    if (!resp.ok || (json.code && json.code !== 'OK')) {
      const baseMsg = json.message || `上传失败 (${resp.status})`;
      const traceSuffix = json.trace_id ? ` [${json.trace_id}]` : '';
      throw new Error(`${baseMsg}${traceSuffix}`);
    }
    return json.data;
  },
  testDatasourceConfig: (body: any) => apiRequest('/api/v1/datasources/test', { method: 'POST', body: JSON.stringify(body) }),
  testDatasource: (code: string) => apiRequest(`/api/v1/datasources/${encodeURIComponent(code)}/test`, { method: 'POST' }),
  queryDatasource: (code: string, sql: string) =>
    apiRequest<{ rowCount: number; rows: any[] }>(`/api/v1/datasources/${encodeURIComponent(code)}/query`, {
      method: 'POST',
      body: JSON.stringify({ sql }),
    }),

  scanMetadata: (code: string) => apiRequest<any>(`/api/v1/metadata/scan/${encodeURIComponent(code)}`, { method: 'POST' }, LONG_TASK_TIMEOUT_MS),
  previewMetadataDiff: (code: string) =>
    apiRequest<{
      datasourceCode: string;
      liveTableCount: number;
      catalogTableCount: number;
      tablesAdded: number;
      tablesDropped: number;
      columnsAdded: number;
      columnsRemoved: number;
      columnsModified: number;
      totalChanges: number;
      items: any[];
    }>(`/api/v1/metadata/diff/${encodeURIComponent(code)}`),
  listMetadataChanges: (params?: { datasourceCode?: string; tableId?: number; changeType?: string; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.datasourceCode) qs.set('datasourceCode', params.datasourceCode);
    if (params?.tableId !== undefined) qs.set('tableId', String(params.tableId));
    if (params?.changeType) qs.set('changeType', params.changeType);
    if (params?.limit) qs.set('limit', String(params.limit));
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/metadata/changes${s ? `?${s}` : ''}`);
  },
  listTables: (layer?: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/metadata/tables${layer ? `?layer=${encodeURIComponent(layer)}` : ''}`),
  listColumns: (tableId: number) => apiRequest<{ items: any[] }>(`/api/v1/metadata/tables/${tableId}/columns`),
  searchMetadataColumns: (keyword: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/metadata/columns/search?keyword=${encodeURIComponent(keyword)}`),
  createTableAsset: (body: any) => apiRequest('/api/v1/metadata/tables', { method: 'POST', body: JSON.stringify(body) }),
  updateTableAsset: (tableId: number, body: any) =>
    apiRequest(`/api/v1/metadata/tables/${tableId}`, { method: 'PUT', body: JSON.stringify(body) }),
  updateColumnMeta: (columnId: number, body: any) =>
    apiRequest(`/api/v1/metadata/columns/${columnId}`, { method: 'PATCH', body: JSON.stringify(body) }),
  executeSync: (body: any) => apiRequest('/api/v1/sync/execute', { method: 'POST', body: JSON.stringify(body) }),

  listDatasets: () => apiRequest<{ items: any[] }>('/api/v1/catalog/datasets'),
  listDataModels: () => apiRequest<{ items: any[] }>('/api/v1/semantic/models'),
  saveDataModel: (body: any) => apiRequest('/api/v1/semantic/models', { method: 'POST', body: JSON.stringify(body) }),
  deleteDataModel: (code: string) => apiRequest(`/api/v1/semantic/models/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  materializePreAgg: (code: string, body: any) =>
    apiRequest<{ modelCode: string; targetTable: string; sql: string; executed: boolean; rowCount?: number; durationMs?: number }>(
      `/api/v1/semantic/models/${encodeURIComponent(code)}/pre-agg/materialize`,
      { method: 'POST', body: JSON.stringify(body) }
    ),
  exportModelYaml: (code: string) =>
    apiRequest<{ modelCode: string; yaml: string }>(`/api/v1/semantic/models/${encodeURIComponent(code)}/yaml`),
  listMetrics: (modelCode?: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/catalog/metrics${modelCode ? `?modelCode=${encodeURIComponent(modelCode)}` : ''}`),
  listAdminMetrics: (modelCode?: string, status?: string) => {
    const qs = new URLSearchParams();
    if (modelCode) qs.set('modelCode', modelCode);
    if (status) qs.set('status', status);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/semantic/metrics${s ? `?${s}` : ''}`);
  },
  reloadSemanticYaml: () => apiRequest('/api/v1/semantic/reload', { method: 'POST' }),
  saveMetric: (body: any) => apiRequest('/api/v1/semantic/metrics', { method: 'POST', body: JSON.stringify(body) }),
  changeMetricStatus: (code: string, status: string) =>
    apiRequest(`/api/v1/semantic/metrics/${encodeURIComponent(code)}/status`, { method: 'PATCH', body: JSON.stringify({ status }) }),
  listMetricVersions: (code: string) => apiRequest<{ items: any[] }>(`/api/v1/semantic/metrics/${encodeURIComponent(code)}/versions`),
  rollbackMetric: (code: string, versionNo: number) =>
    apiRequest(`/api/v1/semantic/metrics/${encodeURIComponent(code)}/rollback/${versionNo}`, { method: 'POST' }),
  queryMetrics: (body: any, headers?: Record<string, string>) =>
    apiRequest<{ rows: any[]; meta: any }>('/api/v1/metrics/query', {
      method: 'POST',
      headers,
      body: JSON.stringify(body),
    }),

  parseLineageSql: (sql: string) =>
    apiRequest<{ upstreamTables: string[] }>('/api/v1/governance/lineage/parse', {
      method: 'POST',
      body: JSON.stringify({ sql }),
    }),
  registerLineage: (body: { sql: string; targetTable: string; sourceJob?: string }) =>
    apiRequest('/api/v1/governance/lineage/register', { method: 'POST', body: JSON.stringify(body) }),
  traceImpact: (nodeId: string, direction: string, depth = 3) =>
    apiRequest(`/api/v1/governance/lineage/impact?nodeId=${encodeURIComponent(nodeId)}&direction=${direction}&depth=${depth}`),
  listLineageColumns: (tableName?: string, keyword?: string) => {
    const qs = new URLSearchParams();
    if (tableName) qs.set('tableName', tableName);
    if (keyword) qs.set('keyword', keyword);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/governance/lineage/columns${s ? `?${s}` : ''}`);
  },
  analyzeColumnImpact: (columnId: string, direction = 'BOTH', depth = 4) =>
    apiRequest<{
      rootColumn: string;
      rootTable: string;
      columnName: string;
      direction: string;
      depth: number;
      nodes: string[];
      nodeDetails: any[];
      edges: any[];
      upstreamCount: number;
      downstreamCount: number;
      affectedTables: string[];
      affectedColumns: string[];
      affectedMetrics: any[];
      affectedDqcRules: any[];
      riskLevel: 'HIGH' | 'MEDIUM' | 'LOW';
    }>(`/api/v1/governance/lineage/column-impact?columnId=${encodeURIComponent(columnId)}&direction=${direction}&depth=${depth}`),
  getMetricLineage: (metricCode: string, depth = 3) =>
    apiRequest(`/api/v1/catalog/metrics/${encodeURIComponent(metricCode)}/lineage?depth=${depth}`),
  listDqcRules: (tableId?: number) =>
    apiRequest<{ items: any[] }>(`/api/v1/governance/dqc/rules${tableId ? `?tableId=${tableId}` : ''}`),
  createDqcRule: (body: any) =>
    apiRequest('/api/v1/governance/dqc/rules', { method: 'POST', body: JSON.stringify(body) }),
  deleteDqcRule: (ruleId: number) =>
    apiRequest(`/api/v1/governance/dqc/rules/${ruleId}`, { method: 'DELETE' }),
  runDqcForTable: (tableId: number) =>
    apiRequest(`/api/v1/governance/dqc/run/${tableId}`, { method: 'POST' }),
  listDqcLogs: (tableId?: number, limit = 50) => {
    const qs = new URLSearchParams({ limit: String(limit) });
    if (tableId) qs.set('tableId', String(tableId));
    return apiRequest<{ items: any[] }>(`/api/v1/governance/dqc/logs?${qs.toString()}`);
  },
  listRlsPolicies: (modelCode?: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/governance/security/rls${modelCode ? `?modelCode=${encodeURIComponent(modelCode)}` : ''}`),
  createRlsPolicy: (body: any) =>
    apiRequest('/api/v1/governance/security/rls', { method: 'POST', body: JSON.stringify(body) }),
  deleteRlsPolicy: (id: number) =>
    apiRequest(`/api/v1/governance/security/rls/${id}`, { method: 'DELETE' }),
  listClsPolicies: () => apiRequest<{ items: any[] }>('/api/v1/governance/security/cls'),
  createClsPolicy: (body: any) =>
    apiRequest('/api/v1/governance/security/cls', { method: 'POST', body: JSON.stringify(body) }),
  deleteClsPolicy: (id: number) =>
    apiRequest(`/api/v1/governance/security/cls/${id}`, { method: 'DELETE' }),
  getAuditStats: () => apiRequest<any>('/api/v1/audit/stats'),
  listAuditLogs: (limit = 20) => apiRequest<{ items: any[] }>(`/api/v1/audit/logs?limit=${limit}`),

  listJobs: () => apiRequest<{ items: any[] }>('/api/v1/scheduler/jobs'),
  saveJob: (body: any) => apiRequest('/api/v1/scheduler/jobs', { method: 'POST', body: JSON.stringify(body) }),
  triggerJob: (name: string) => apiRequest(`/api/v1/scheduler/jobs/${encodeURIComponent(name)}/trigger`, { method: 'POST' }),
  pauseJob: (name: string) => apiRequest(`/api/v1/scheduler/jobs/${encodeURIComponent(name)}/pause`, { method: 'POST' }),
  resumeJob: (name: string) => apiRequest(`/api/v1/scheduler/jobs/${encodeURIComponent(name)}/resume`, { method: 'POST' }),
  deleteJob: (name: string) => apiRequest(`/api/v1/scheduler/jobs/${encodeURIComponent(name)}`, { method: 'DELETE' }),
  listJobLogs: () => apiRequest<{ items: any[] }>('/api/v1/scheduler/logs'),

  // 数据集成（入仓采集 / 数据共享 / 跨库直传 / 整库批量同步）
  listSyncTasks: (direction?: string, batchGroup?: string) => {
    const qs = new URLSearchParams();
    if (direction && direction !== 'ALL') qs.set('direction', direction);
    if (batchGroup) qs.set('batchGroup', batchGroup);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/integration/tasks${s ? `?${s}` : ''}`);
  },
  saveSyncTask: (body: any) => apiRequest('/api/v1/integration/tasks', { method: 'POST', body: JSON.stringify(body) }),
  createBatchSyncTasks: (body: any) =>
    apiRequest<any>('/api/v1/integration/tasks/batch', { method: 'POST', body: JSON.stringify(body) }),
  runBatchSyncTasks: (body: { taskCodes?: string[]; batchGroup?: string; concurrency?: number }) =>
    apiRequest<any>('/api/v1/integration/tasks/batch-run', { method: 'POST', body: JSON.stringify(body) }, LONG_TASK_TIMEOUT_MS),
  deleteBatchSyncTasks: (taskCodes: string[]) =>
    apiRequest<{ deletedCount: number; deletedTaskCodes: string[] }>('/api/v1/integration/tasks/batch-delete', {
      method: 'POST',
      body: JSON.stringify({ taskCodes }),
    }),
  deleteSyncTask: (code: string) => apiRequest(`/api/v1/integration/tasks/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  runSyncTask: (code: string) => apiRequest(`/api/v1/integration/tasks/${encodeURIComponent(code)}/run`, { method: 'POST' }, LONG_TASK_TIMEOUT_MS),
  resumeSyncTask: (code: string, runId?: string) =>
    apiRequest<any>(`/api/v1/integration/tasks/${encodeURIComponent(code)}/resume`, {
      method: 'POST',
      body: JSON.stringify(runId ? { runId } : {}),
    }, LONG_TASK_TIMEOUT_MS),
  listSyncCheckpoints: (params?: { taskCode?: string; runId?: string; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.taskCode) qs.set('taskCode', params.taskCode);
    if (params?.runId) qs.set('runId', params.runId);
    if (params?.limit) qs.set('limit', String(params.limit));
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/integration/checkpoints${s ? `?${s}` : ''}`);
  },
  listSyncLogs: () => apiRequest<{ items: any[] }>('/api/v1/integration/logs'),
  listSyncDirtyRecords: (params?: { taskCode?: string; runId?: string; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.taskCode) qs.set('taskCode', params.taskCode);
    if (params?.runId) qs.set('runId', params.runId);
    if (params?.limit) qs.set('limit', String(params.limit));
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/integration/dirty-records${s ? `?${s}` : ''}`);
  },
  introspectTables: (dsCode: string) =>
    apiRequest<{ items: string[] }>(`/api/v1/integration/introspect/tables?datasourceCode=${encodeURIComponent(dsCode)}`),
  introspectTablesDetail: (dsCode: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/integration/introspect/tables-detail?datasourceCode=${encodeURIComponent(dsCode)}`),
  introspectColumns: (dsCode: string, tableName: string) =>
    apiRequest<{ items: any[] }>(
      `/api/v1/integration/introspect/columns?datasourceCode=${encodeURIComponent(dsCode)}&tableName=${encodeURIComponent(tableName)}`
    ),

  // 研发工作台（DAG 流水线）
  listWorkflows: () => apiRequest<{ items: any[] }>('/api/v1/workflows'),
  saveWorkflow: (body: any) => apiRequest('/api/v1/workflows', { method: 'POST', body: JSON.stringify(body) }),
  deleteWorkflow: (code: string) => apiRequest(`/api/v1/workflows/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  runWorkflow: (code: string) => apiRequest<any>(`/api/v1/workflows/${encodeURIComponent(code)}/run`, { method: 'POST' }, LONG_TASK_TIMEOUT_MS),
  listWorkflowInstances: (code: string) => apiRequest<{ items: any[] }>(`/api/v1/workflows/${encodeURIComponent(code)}/instances`),

  // 集群节点监控与负载保护
  getClusterOverview: () => apiRequest<any>('/api/v1/cluster/overview'),
  getClusterExecutors: () => apiRequest<Record<string, any>>('/api/v1/cluster/executors'),
  updateClusterThresholds: (body: { cpuThresholdPct?: number; heapThresholdPct?: number; maxSlots?: number }) =>
    apiRequest<any>('/api/v1/cluster/thresholds', { method: 'PUT', body: JSON.stringify(body) }),
  setClusterNodeDrain: (nodeId: string, draining: boolean) =>
    apiRequest<any>(`/api/v1/cluster/nodes/${encodeURIComponent(nodeId)}/drain`, {
      method: 'POST',
      body: JSON.stringify({ draining }),
    }),

  // Kettle 风格可视化 ETL（Transform）
  listEtlTransforms: () => apiRequest<{ items: any[] }>('/api/v1/etl/transforms'),
  saveEtlTransform: (body: any) => apiRequest<any>('/api/v1/etl/transforms', { method: 'POST', body: JSON.stringify(body) }),
  deleteEtlTransform: (code: string) =>
    apiRequest<any>(`/api/v1/etl/transforms/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  inferEtlSchema: (graph: any) =>
    apiRequest<{ schemas: Record<string, { inputFields: any[]; outputFields: any[] }> }>('/api/v1/etl/schema', {
      method: 'POST',
      body: JSON.stringify({ graph }),
    }),
  previewEtlStep: (graph: any, stepId: string, limit = 50) =>
    apiRequest<{ stepId: string; stepName: string; columns: string[]; rows: any[]; totalPreviewed: number }>(
      '/api/v1/etl/preview',
      { method: 'POST', body: JSON.stringify({ graph, stepId, limit }) }
    ),
  compileEtlSql: (graph: any) =>
    apiRequest<{ eligible: boolean; reason: string; sinkType: string; targetName: string; writeMode: string; selectSql: string; executeSql: string }>(
      '/api/v1/etl/compile-sql',
      { method: 'POST', body: JSON.stringify({ graph }) }
    ),
  runEtlTransform: (code: string) =>
    apiRequest<any>(`/api/v1/etl/transforms/${encodeURIComponent(code)}/run`, { method: 'POST' }, LONG_TASK_TIMEOUT_MS),
  listEtlLogs: (transformCode?: string) =>
    apiRequest<{ items: any[] }>(
      `/api/v1/etl/logs${transformCode ? `?transformCode=${encodeURIComponent(transformCode)}` : ''}`
    ),
  listEtlUnitTests: (transformCode: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/etl/transforms/${encodeURIComponent(transformCode)}/tests`),
  saveEtlUnitTest: (body: any) =>
    apiRequest<any>('/api/v1/etl/tests', { method: 'POST', body: JSON.stringify(body) }),
  deleteEtlUnitTest: (testCode: string) =>
    apiRequest<any>(`/api/v1/etl/tests/${encodeURIComponent(testCode)}`, { method: 'DELETE' }),
  runEtlUnitTest: (testCode: string, graph?: any) =>
    apiRequest<any>(`/api/v1/etl/tests/${encodeURIComponent(testCode)}/run`, {
      method: 'POST',
      body: JSON.stringify(graph ? { graph } : {}),
    }),
  runAllEtlUnitTests: (transformCode: string, graph?: any) =>
    apiRequest<any>(`/api/v1/etl/transforms/${encodeURIComponent(transformCode)}/tests/run-all`, {
      method: 'POST',
      body: JSON.stringify(graph ? { graph } : {}),
    }),
  // 工作流日期区间补数 & 飞书/钉钉 Webhook 告警
  backfillWorkflow: (code: string, body: { startDate: string; endDate: string; stopOnError: boolean }) =>
    apiRequest<any>(`/api/v1/workflows/${encodeURIComponent(code)}/backfill`, {
      method: 'POST',
      body: JSON.stringify(body),
    }, LONG_TASK_TIMEOUT_MS),
  listAlertChannels: () => apiRequest<{ items: any[] }>('/api/v1/alerts/channels'),
  saveAlertChannel: (body: any) =>
    apiRequest<any>('/api/v1/alerts/channels', { method: 'POST', body: JSON.stringify(body) }),
  deleteAlertChannel: (code: string) =>
    apiRequest<any>(`/api/v1/alerts/channels/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  testAlertChannel: (code: string) =>
    apiRequest<any>(`/api/v1/alerts/channels/${encodeURIComponent(code)}/test`, { method: 'POST' }),
  listAlertLogs: () => apiRequest<{ items: any[] }>('/api/v1/alerts/logs?limit=50'),
  // 元数据注入（MDI 批量表模板）
  listEtlMdiJobs: () => apiRequest<{ items: any[] }>('/api/v1/etl/mdi'),
  saveEtlMdiJob: (body: any) =>
    apiRequest<any>('/api/v1/etl/mdi', { method: 'POST', body: JSON.stringify(body) }),
  deleteEtlMdiJob: (code: string) =>
    apiRequest<any>(`/api/v1/etl/mdi/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  runEtlMdiJob: (code: string) =>
    apiRequest<any>(`/api/v1/etl/mdi/${encodeURIComponent(code)}/run`, { method: 'POST' }, LONG_TASK_TIMEOUT_MS),
  // 多环境隔离与跨环境发布（DEV / TEST / PROD）
  listEnvironments: () => apiRequest<{ currentEnv: string; items: any[] }>('/api/v1/environments'),
  updateEnvironment: (envCode: string, body: any) =>
    apiRequest<any>(`/api/v1/environments/${encodeURIComponent(envCode)}`, { method: 'PUT', body: JSON.stringify(body) }),
  previewEnvRouting: (transformCode: string, targetEnv: string) =>
    apiRequest<{ transformCode: string; transformName: string; targetEnv: string; routes: any[] }>('/api/v1/environments/preview-routing', {
      method: 'POST',
      body: JSON.stringify({ transformCode, targetEnv }),
    }),
  promoteEnvAsset: (body: any) =>
    apiRequest<any>('/api/v1/environments/promote', { method: 'POST', body: JSON.stringify(body) }),
  rollbackEnvRelease: (id: number) =>
    apiRequest<any>(`/api/v1/environments/releases/${id}/rollback`, { method: 'POST' }),
  listEnvReleases: (assetCode?: string, toEnv?: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/environments/releases?limit=50${assetCode ? `&assetCode=${encodeURIComponent(assetCode)}` : ''}${toEnv ? `&toEnv=${encodeURIComponent(toEnv)}` : ''}`),
  // 实时 CDC（Oracle LogMiner / SCN / MySQL / PG）
  listCdcStreams: () => apiRequest<{ items: any[] }>('/api/v1/cdc/streams'),
  saveCdcStream: (body: any) =>
    apiRequest<any>('/api/v1/cdc/streams', { method: 'POST', body: JSON.stringify(body) }),
  deleteCdcStream: (code: string) =>
    apiRequest<any>(`/api/v1/cdc/streams/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  startCdcStream: (code: string) =>
    apiRequest<any>(`/api/v1/cdc/streams/${encodeURIComponent(code)}/start`, { method: 'POST' }),
  stopCdcStream: (code: string) =>
    apiRequest<any>(`/api/v1/cdc/streams/${encodeURIComponent(code)}/stop`, { method: 'POST' }),
  pollCdcStream: (code: string) =>
    apiRequest<any>(`/api/v1/cdc/streams/${encodeURIComponent(code)}/poll`, { method: 'POST' }, LONG_TASK_TIMEOUT_MS),
  resetCdcSnapshot: (code: string) =>
    apiRequest<any>(`/api/v1/cdc/streams/${encodeURIComponent(code)}/reset-snapshot`, { method: 'POST' }),
  listCdcEvents: (code: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/cdc/streams/${encodeURIComponent(code)}/events?limit=50`),
  getOracleCdcGuide: () => apiRequest<any>('/api/v1/cdc/oracle-guide'),

  // ODS 与生产库数据对账及差异一键补齐
  listReconcileRules: () => apiRequest<{ items: any[] }>('/api/v1/reconcile/rules'),
  saveReconcileRule: (body: any) =>
    apiRequest<any>('/api/v1/reconcile/rules', { method: 'POST', body: JSON.stringify(body) }),
  deleteReconcileRule: (ruleCode: string) =>
    apiRequest<any>(`/api/v1/reconcile/rules/${encodeURIComponent(ruleCode)}`, { method: 'DELETE' }),
  runReconcileRule: (ruleCode: string) =>
    apiRequest<any>(`/api/v1/reconcile/rules/${encodeURIComponent(ruleCode)}/run`, { method: 'POST' }, LONG_TASK_TIMEOUT_MS),
  healReconcileRun: (runId: number, mode: 'AUTO' | 'PK_UPSERT' | 'SLICE_RELOAD' = 'AUTO') =>
    apiRequest<any>(`/api/v1/reconcile/runs/${runId}/heal`, {
      method: 'POST',
      body: JSON.stringify({ mode }),
    }, LONG_TASK_TIMEOUT_MS),
  listReconcileRuns: (limit = 30) =>
    apiRequest<{ items: any[] }>(`/api/v1/reconcile/runs?limit=${limit}`),
  injectReconcileDemoDiff: () =>
    apiRequest<any>('/api/v1/reconcile/demo/inject-diff', { method: 'POST' }),

  // Kafka 实时流式入仓（Hazelcast Jet + JSON Path 拆列 + DLQ 死信队列）
  listKafkaStreamJobs: () => apiRequest<{ items: any[] }>('/api/v1/streaming/kafka/jobs'),
  saveKafkaStreamJob: (body: any) =>
    apiRequest<any>('/api/v1/streaming/kafka/jobs', { method: 'POST', body: JSON.stringify(body) }),
  startKafkaStreamJob: (jobCode: string) =>
    apiRequest<any>(`/api/v1/streaming/kafka/jobs/${encodeURIComponent(jobCode)}/start`, { method: 'POST' }),
  stopKafkaStreamJob: (jobCode: string) =>
    apiRequest<any>(`/api/v1/streaming/kafka/jobs/${encodeURIComponent(jobCode)}/stop`, { method: 'POST' }),
  simulateKafkaStreamJob: (jobCode: string, count = 50, dirtyCount = 0) =>
    apiRequest<any>(
      `/api/v1/streaming/kafka/jobs/${encodeURIComponent(jobCode)}/simulate?count=${count}&dirtyCount=${dirtyCount}`,
      { method: 'POST' }
    ),
  previewKafkaStreamTarget: (jobCode: string, limit = 30) =>
    apiRequest<{ items: any[] }>(`/api/v1/streaming/kafka/jobs/${encodeURIComponent(jobCode)}/preview?limit=${limit}`),
  listKafkaDlqRecords: (jobCode: string, status?: string, limit = 100) => {
    const qs = new URLSearchParams({ limit: String(limit) });
    if (status && status !== 'ALL') qs.set('status', status);
    return apiRequest<{ items: any[] }>(
      `/api/v1/streaming/kafka/jobs/${encodeURIComponent(jobCode)}/dlq?${qs.toString()}`
    );
  },
  replayKafkaDlqRecords: (jobCode: string, body?: { dlqIds?: number[]; overridePayload?: string }) =>
    apiRequest<any>(`/api/v1/streaming/kafka/jobs/${encodeURIComponent(jobCode)}/dlq/replay`, {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  clearKafkaDlqRecords: (jobCode: string, status?: string) =>
    apiRequest<any>(
      `/api/v1/streaming/kafka/jobs/${encodeURIComponent(jobCode)}/dlq${status && status !== 'ALL' ? `?status=${encodeURIComponent(status)}` : ''}`,
      { method: 'DELETE' }
    ),
  deleteKafkaStreamJob: (jobCode: string) =>
    apiRequest<any>(`/api/v1/streaming/kafka/jobs/${encodeURIComponent(jobCode)}`, { method: 'DELETE' }),
};
