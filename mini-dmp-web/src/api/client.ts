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
  searchUnifiedCatalog: (params?: {
    keyword?: string;
    assetType?: string;
    domain?: string;
    layer?: string;
    status?: string;
    owner?: string;
    certification?: string;
    tag?: string;
    onlyFavorites?: boolean;
    sortBy?: 'DEFAULT' | 'HOT' | 'FAVORITES';
  }) => {
    const qs = new URLSearchParams();
    if (params?.keyword) qs.set('keyword', params.keyword);
    if (params?.assetType) qs.set('assetType', params.assetType);
    if (params?.domain) qs.set('domain', params.domain);
    if (params?.layer) qs.set('layer', params.layer);
    if (params?.status) qs.set('status', params.status);
    if (params?.owner) qs.set('owner', params.owner);
    if (params?.certification) qs.set('certification', params.certification);
    if (params?.tag) qs.set('tag', params.tag);
    if (params?.onlyFavorites) qs.set('onlyFavorites', 'true');
    if (params?.sortBy && params.sortBy !== 'DEFAULT') qs.set('sortBy', params.sortBy);
    const s = qs.toString();
    return apiRequest<{
      total: number;
      globalTotal: number;
      typeCounts: Record<string, number>;
      facets: {
        domains: Array<{ value: string; count: number }>;
        owners: Array<{ value: string; count: number }>;
        statuses: Array<{ value: string; count: number }>;
        layers: Array<{ value: string; count: number }>;
        certifications: Array<{ value: string; count: number }>;
        tags: Array<{ value: string; count: number }>;
      };
      hotAssets: any[];
      marketplaceSummary: {
        myFavorites: number;
        pendingRequests: number;
        totalComments: number;
        totalViews: number;
      };
      items: any[];
    }>(`/api/v1/assets/catalog${s ? `?${s}` : ''}`);
  },
  getUnifiedAssetRelations: (urn: string) =>
    apiRequest<{ urn: string; asset?: any; related: any[] }>(
      `/api/v1/assets/catalog/relations?urn=${encodeURIComponent(urn)}`
    ),
  saveAssetGovernance: (body: {
    assetUrn: string;
    certification: string;
    certificationNote?: string;
    tags: string[];
    steward?: string;
  }) =>
    apiRequest<any>('/api/v1/assets/catalog/governance', {
      method: 'PUT',
      body: JSON.stringify(body),
    }),
  listAssetTags: () =>
    apiRequest<{ items: Array<{ tag: string; count: number }> }>('/api/v1/assets/catalog/tags'),
  listGlossaryTerms: (params?: { keyword?: string; category?: string }) => {
    const qs = new URLSearchParams();
    if (params?.keyword) qs.set('keyword', params.keyword);
    if (params?.category) qs.set('category', params.category);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/assets/catalog/glossary${s ? `?${s}` : ''}`);
  },
  saveGlossaryTerm: (body: any) =>
    apiRequest<any>('/api/v1/assets/catalog/glossary', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  deleteGlossaryTerm: (termId: string) =>
    apiRequest<{ termId: string; deleted: boolean }>(
      `/api/v1/assets/catalog/glossary/${encodeURIComponent(termId)}`,
      { method: 'DELETE' }
    ),
  saveGlossaryBinding: (termId: string, body: { assetUrn: string; columnName?: string; bound: boolean }) =>
    apiRequest<any>(`/api/v1/assets/catalog/glossary/${encodeURIComponent(termId)}/bindings`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  toggleAssetFavorite: (assetUrn: string, userId = 'admin') =>
    apiRequest<{ assetUrn: string; favorited: boolean; favoriteCount: number }>(
      '/api/v1/assets/catalog/favorites/toggle',
      { method: 'POST', body: JSON.stringify({ assetUrn, userId }) }
    ),
  recordAssetView: (assetUrn: string) =>
    apiRequest<{ assetUrn: string; viewCount: number; heatScore: number }>(
      '/api/v1/assets/catalog/view',
      { method: 'POST', body: JSON.stringify({ assetUrn }) }
    ),
  listAssetComments: (urn?: string) =>
    apiRequest<{ items: any[] }>(
      `/api/v1/assets/catalog/comments${urn ? `?urn=${encodeURIComponent(urn)}` : ''}`
    ),
  addAssetComment: (body: { assetUrn: string; author?: string; commentType?: string; content: string }) =>
    apiRequest<any>('/api/v1/assets/catalog/comments', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  deleteAssetComment: (commentId: string) =>
    apiRequest<{ commentId: string; deleted: boolean }>(
      `/api/v1/assets/catalog/comments/${encodeURIComponent(commentId)}`,
      { method: 'DELETE' }
    ),
  listAssetAccessRequests: (params?: { status?: string; urn?: string }) => {
    const qs = new URLSearchParams();
    if (params?.status) qs.set('status', params.status);
    if (params?.urn) qs.set('urn', params.urn);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/assets/catalog/access-requests${s ? `?${s}` : ''}`);
  },
  createAssetAccessRequest: (body: {
    assetUrn: string;
    assetName: string;
    assetType: string;
    applicant?: string;
    accessLevel: string;
    expireDays: number;
    reason: string;
  }) =>
    apiRequest<any>('/api/v1/assets/catalog/access-requests', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  reviewAssetAccessRequest: (
    requestId: string,
    body: { action: 'APPROVE' | 'REJECT'; reviewer?: string; reviewComment?: string }
  ) =>
    apiRequest<any>(`/api/v1/assets/catalog/access-requests/${encodeURIComponent(requestId)}/review`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  getAssetGovernanceOverview: () =>
    apiRequest<{
      inspectedAt: string;
      kpis: {
        totalAssets: number;
        healthScore: number;
        certifiedCount: number;
        certifiedRate: number;
        documentedCount: number;
        documentedRate: number;
        taggedCount: number;
        taggedRate: number;
        totalTables: number;
        dqcCoveredTables: number;
        dqcCoverageRate: number;
        hotCount: number;
        warmCount: number;
        coldCount: number;
        zombieCount: number;
        archivedCount: number;
        issueAssetCount: number;
        totalStorageBytes: number;
      };
      byAssetType: any[];
      byDomain: any[];
      lifecycleDistribution: Array<{ tier: string; label: string; count: number }>;
      issueSummary: Array<{ issueType: string; label: string; count: number }>;
      inspectionItems: any[];
      recentActions: any[];
    }>('/api/v1/assets/catalog/cockpit/overview'),
  runAssetLifecycleInspection: (body?: { tier?: string; issueType?: string; domain?: string }) =>
    apiRequest<{ inspectedAt: string; kpis: any; total: number; items: any[] }>(
      '/api/v1/assets/catalog/cockpit/inspect',
      { method: 'POST', body: JSON.stringify(body || {}) }
    ),
  applyAssetLifecycleAction: (body: {
    assetUrn: string;
    assetName: string;
    assetType: string;
    actionType: 'MARK_DEPRECATED' | 'ARCHIVE' | 'SET_TTL' | 'KEEP_ACTIVE';
    ttlDays?: number;
    operator?: string;
    reason?: string;
  }) =>
    apiRequest<any>('/api/v1/assets/catalog/cockpit/lifecycle-action', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  listAssetLifecycleActions: (params?: { urn?: string; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.urn) qs.set('urn', params.urn);
    if (params?.limit) qs.set('limit', String(params.limit));
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/assets/catalog/cockpit/lifecycle-actions${s ? `?${s}` : ''}`);
  },
  executeSync: (body: any) => apiRequest('/api/v1/sync/execute', { method: 'POST', body: JSON.stringify(body) }),

  listDatasets: () => apiRequest<{ items: any[] }>('/api/v1/catalog/datasets'),
  listDataModels: () => apiRequest<{ items: any[] }>('/api/v1/semantic/models'),
  saveDataModel: (body: any) => apiRequest('/api/v1/semantic/models', { method: 'POST', body: JSON.stringify(body) }),
  deleteDataModel: (code: string) => apiRequest(`/api/v1/semantic/models/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  materializePreAgg: (code: string, body: any) =>
    apiRequest<{ modelCode: string; targetTable: string; sql: string; executed: boolean; rowCount?: number; durationMs?: number; warnings?: string[] }>(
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
  changeMetricStatus: (code: string, status: string, force = false) =>
    apiRequest(`/api/v1/semantic/metrics/${encodeURIComponent(code)}/status`, {
      method: 'PATCH',
      body: JSON.stringify({ status, force }),
    }),
  getMetricImpact: (code: string) =>
    apiRequest<{
      metricCode: string;
      metricName: string;
      status: string;
      blockingCount: number;
      canDeprecate: boolean;
      canDelete: boolean;
      downstreamMetrics: Array<{ metricCode: string; metricName: string; metricType: string; status: string }>;
      dataApps: Array<{ appId: string; name: string; owner: string }>;
      reports: Array<{ reportId: string; name: string; status: string; owner: string }>;
    }>(`/api/v1/semantic/metrics/${encodeURIComponent(code)}/impact`),
  deleteMetric: (code: string) =>
    apiRequest<{ deleted: string }>(`/api/v1/semantic/metrics/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  updateMetricGovernance: (
    code: string,
    body: {
      certLevel?: 'GOLD' | 'SILVER' | 'NONE';
      securityLevel?: 'L1' | 'L2' | 'L3' | 'L4';
      tags?: string[];
      bizOwner?: string;
      techOwner?: string;
      bizCaliber?: string;
      unit?: string;
    }
  ) =>
    apiRequest<any>(`/api/v1/semantic/metrics/${encodeURIComponent(code)}/governance`, {
      method: 'PATCH',
      body: JSON.stringify(body),
    }),
  batchMetricAction: (body: {
    action: 'PUBLISH' | 'DEPRECATE' | 'CERTIFY' | 'ADD_TAG' | 'ASSIGN_OWNER';
    metricCodes: string[];
    params?: Record<string, any>;
  }) =>
    apiRequest<{
      action: string;
      total: number;
      succeededCount: number;
      failedCount: number;
      succeeded: string[];
      failed: Array<{ metricCode: string; reason: string }>;
    }>('/api/v1/semantic/metrics/batch-action', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  listMetricApprovals: (params?: { status?: string; metricCode?: string }) => {
    const qs = new URLSearchParams();
    if (params?.status) qs.set('status', params.status);
    if (params?.metricCode) qs.set('metricCode', params.metricCode);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/semantic/metrics/approvals${s ? `?${s}` : ''}`);
  },
  submitMetricApproval: (body: {
    actionType: 'PUBLISH' | 'UPDATE' | 'DEPRECATE';
    metricCode: string;
    reason?: string;
    payload?: Record<string, any>;
  }) =>
    apiRequest<any>('/api/v1/semantic/metrics/approvals', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  reviewMetricApproval: (
    requestId: string,
    body: { action: 'APPROVE' | 'REJECT'; reviewComment?: string }
  ) =>
    apiRequest<any>(`/api/v1/semantic/metrics/approvals/${encodeURIComponent(requestId)}/review`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  withdrawMetricApproval: (requestId: string) =>
    apiRequest<any>(`/api/v1/semantic/metrics/approvals/${encodeURIComponent(requestId)}/withdraw`, {
      method: 'POST',
      body: JSON.stringify({}),
    }),
  listMetricAlerts: (metricCode?: string) =>
    apiRequest<{ items: any[] }>(
      `/api/v1/semantic/metrics/alerts${metricCode ? `?metricCode=${encodeURIComponent(metricCode)}` : ''}`
    ),
  saveMetricAlert: (body: {
    ruleCode: string;
    ruleName: string;
    metricCode: string;
    checkType: 'THRESHOLD_GT' | 'THRESHOLD_LT' | 'DOD_DROP_PCT' | 'DOD_SPIKE_PCT';
    thresholdValue: number;
    channelCode?: string;
    severity?: 'WARN' | 'CRITICAL';
    enabled?: boolean;
    owner?: string;
  }) =>
    apiRequest<any>('/api/v1/semantic/metrics/alerts', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  deleteMetricAlert: (ruleCode: string) =>
    apiRequest<{ deleted: string }>(`/api/v1/semantic/metrics/alerts/${encodeURIComponent(ruleCode)}`, {
      method: 'DELETE',
    }),
  evaluateMetricAlert: (ruleCode: string) =>
    apiRequest<{
      ruleCode: string;
      ruleName: string;
      metricCode: string;
      checkType: string;
      thresholdValue: number;
      observedValue: number;
      triggered: boolean;
      status: string;
      message: string;
      notification?: any;
    }>(`/api/v1/semantic/metrics/alerts/${encodeURIComponent(ruleCode)}/evaluate`, {
      method: 'POST',
      body: JSON.stringify({}),
    }),
  evaluateAllMetricAlerts: () =>
    apiRequest<{
      totalChecked: number;
      triggeredCount: number;
      okCount: number;
      errorCount: number;
      items: any[];
    }>('/api/v1/semantic/metrics/alerts/evaluate-all', {
      method: 'POST',
      body: JSON.stringify({}),
    }),
  getMetricGovernanceOverview: (modelCode?: string) =>
    apiRequest<{
      kpis: {
        totalMetrics: number;
        publishedCount: number;
        draftCount: number;
        deprecatedCount: number;
        certifiedCount: number;
        goldCount: number;
        silverCount: number;
        certifiedRate: number;
        avgComplianceScore: number;
        passCount: number;
        warnCount: number;
        failCount: number;
        zombieCount: number;
        duplicateGroupCount: number;
        pendingApprovals: number;
        enabledAlerts: number;
      };
      issueBreakdown: Array<{ category: string; count: number }>;
      attentionMetrics: any[];
      duplicates: any[];
    }>(`/api/v1/semantic/metrics/governance/overview${modelCode ? `?modelCode=${encodeURIComponent(modelCode)}` : ''}`),
  detectMetricDuplicates: (modelCode?: string) =>
    apiRequest<{ items: any[] }>(
      `/api/v1/semantic/metrics/duplicates${modelCode ? `?modelCode=${encodeURIComponent(modelCode)}` : ''}`
    ),
  analyzeMetricAttribution: (
    metricCode: string,
    body?: { currentDate?: string; baselineDate?: string; dimension?: string; topN?: number }
  ) =>
    apiRequest<{
      metricCode: string;
      metricName: string;
      modelCode: string;
      unit: string;
      sufficientData: boolean;
      message?: string;
      currentDate?: string;
      baselineDate?: string;
      currentTotal?: number;
      baselineTotal?: number;
      totalDelta?: number;
      totalDeltaPct?: number;
      dimensions: Array<{
        dimCode: string;
        dimName: string;
        topDriver?: any;
        items: Array<{
          dimValue: string;
          currentValue: number;
          baselineValue: number;
          delta: number;
          changePct: number;
          contributionPct: number;
        }>;
      }>;
    }>(`/api/v1/semantic/metrics/${encodeURIComponent(metricCode)}/attribution`, {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  exportMetricDictionary: (modelCode?: string) =>
    apiRequest<{
      schemaVersion: string;
      exportedAt: string;
      count: number;
      metrics: any[];
    }>(`/api/v1/semantic/metrics/export${modelCode ? `?modelCode=${encodeURIComponent(modelCode)}` : ''}`),
  importMetricDictionary: (body: { metrics: any[]; overwrite?: boolean }) =>
    apiRequest<{
      total: number;
      importedCount: number;
      skippedCount: number;
      failedCount: number;
      imported: string[];
      skipped: string[];
      failed: Array<{ metricCode: string; reason: string }>;
    }>('/api/v1/semantic/metrics/import', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  listModifiers: (modelCode?: string) =>
    apiRequest<{ items: any[] }>(
      `/api/v1/semantic/modifiers${modelCode ? `?modelCode=${encodeURIComponent(modelCode)}` : ''}`
    ),
  saveModifier: (body: {
    modifierCode: string;
    modifierName: string;
    modelCode: string;
    filterExpr: string;
    description?: string;
    owner?: string;
  }) => apiRequest<any>('/api/v1/semantic/modifiers', { method: 'POST', body: JSON.stringify(body) }),
  deleteModifier: (code: string) =>
    apiRequest<{ deleted: string }>(`/api/v1/semantic/modifiers/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  listMetricVersions: (code: string) => apiRequest<{ items: any[] }>(`/api/v1/semantic/metrics/${encodeURIComponent(code)}/versions`),
  rollbackMetric: (code: string, versionNo: number) =>
    apiRequest(`/api/v1/semantic/metrics/${encodeURIComponent(code)}/rollback/${versionNo}`, { method: 'POST' }),
  queryMetrics: (body: any, headers?: Record<string, string>, signal?: AbortSignal) =>
    apiRequest<{ rows: any[]; meta: any }>('/api/v1/metrics/query', {
      method: 'POST',
      headers,
      signal,
      body: JSON.stringify(body),
    }),
  cancelMetricQuery: (traceId: string) =>
    apiRequest<{ traceId: string; cancelled: boolean; activeQueries: number }>(
      `/api/v1/metrics/query/${encodeURIComponent(traceId)}/cancel`,
      { method: 'POST' }
    ),
  queryDimensionValues: (body: any, headers?: Record<string, string>) =>
    apiRequest<{ items: any[]; compiledSql?: string }>('/api/v1/catalog/dimensions/values', {
      method: 'POST',
      headers,
      body: JSON.stringify(body),
    }),
  drillthroughMetrics: (body: any, headers?: Record<string, string>) =>
    apiRequest<{ rows: any[]; meta: { rowCount: number; durationMs: number; compiledSql: string } }>(
      '/api/v1/metrics/drillthrough',
      {
        method: 'POST',
        headers,
        body: JSON.stringify(body),
      }
    ),
  // 全局一致性维度注册 + 跨模型 Drill-Across 联合查询
  listConformedDimensions: () =>
    apiRequest<{ items: any[] }>('/api/v1/semantic/conformed-dimensions'),
  saveConformedDimension: (body: {
    conformedCode: string;
    conformedName: string;
    dataType?: string;
    isTimeDim?: boolean;
    standardTable?: string;
    standardKeyCol?: string;
    domainCode?: string;
    description?: string;
    owner?: string;
  }) =>
    apiRequest<any>('/api/v1/semantic/conformed-dimensions', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  deleteConformedDimension: (conformedCode: string) =>
    apiRequest<{ deleted: string }>(
      `/api/v1/semantic/conformed-dimensions/${encodeURIComponent(conformedCode)}`,
      { method: 'DELETE' }
    ),
  getCommonConformedDimensions: (metricCodes: string[]) =>
    apiRequest<{
      models: Array<{ modelCode: string; modelName: string; metrics: string[] }>;
      crossModel: boolean;
      commonDimensions: Array<{
        conformedCode: string;
        conformedName: string;
        dataType: string;
        isTimeDim: boolean;
        description?: string;
        modelDimMappings: Record<string, string>;
      }>;
      message: string;
    }>('/api/v1/semantic/drill-across/common-dimensions', {
      method: 'POST',
      body: JSON.stringify({ metricCodes }),
    }),
  queryDrillAcross: (
    body: {
      metricCodes: string[];
      conformedDims?: string[];
      startDate?: string;
      endDate?: string;
      dateRangePreset?: string;
      timeGranularity?: string;
      filters?: Record<string, string>;
      orderBy?: string;
      orderDir?: string;
      limit?: number;
      dryRun?: boolean;
    },
    headers?: Record<string, string>
  ) =>
    apiRequest<{
      rows: any[];
      meta: {
        rowCount: number;
        durationMs: number;
        dryRun?: boolean;
        crossModel: boolean;
        modelsInvolved: string[];
        conformedDims: string[];
        metrics: string[];
        compiledSql: string;
        modelSqls: Record<string, string>;
        hitPreAggs: Record<string, string>;
        warnings?: string[];
      };
    }>('/api/v1/metrics/drill-across', {
      method: 'POST',
      headers,
      body: JSON.stringify(body),
    }),
  // M6.3 数据应用持久化、短链分享与即席 SQL 历史
  listDataApps: () => apiRequest<{ items: any[] }>('/api/v1/apps'),
  saveDataApp: (body: any) => apiRequest<any>('/api/v1/apps', { method: 'POST', body: JSON.stringify(body) }),
  deleteDataApp: (appId: string) =>
    apiRequest<{ appId: string; deleted: boolean }>(`/api/v1/apps/${encodeURIComponent(appId)}`, { method: 'DELETE' }),
  createAppShortLink: (state: any) =>
    apiRequest<{ shortCode: string; appId: string }>('/api/v1/apps/share', {
      method: 'POST',
      body: JSON.stringify(state),
    }),
  resolveAppShortLink: (shortCode: string) =>
    apiRequest<any>(`/api/v1/apps/short/${encodeURIComponent(shortCode)}`),
  listSqlHistory: (limit = 30) => apiRequest<{ items: any[] }>(`/api/v1/sql-history?limit=${limit}`),
  recordSqlHistory: (body: { dsCode: string; sql: string; rowCount: number; durationMs: number; time: string }) =>
    apiRequest<{ saved: boolean }>('/api/v1/sql-history', { method: 'POST', body: JSON.stringify(body) }),
  clearSqlHistory: () => apiRequest<{ cleared: number }>('/api/v1/sql-history', { method: 'DELETE' }),

  parseLineageSql: (sql: string, targetTable?: string) =>
    apiRequest<{
      targetTable?: string;
      upstreamTables: string[];
      ctes?: string[];
      columnLineages?: Array<{ upstream: string; downstream: string; expression: string; transformType: string }>;
    }>('/api/v1/governance/lineage/parse', {
      method: 'POST',
      body: JSON.stringify(targetTable ? { sql, targetTable } : { sql }),
    }),
  registerLineage: (body: { sql: string; targetTable: string; sourceJob?: string }) =>
    apiRequest('/api/v1/governance/lineage/register', { method: 'POST', body: JSON.stringify(body) }),
  traceImpact: (nodeId: string, direction: string, depth = 3) =>
    apiRequest(`/api/v1/governance/lineage/impact?nodeId=${encodeURIComponent(nodeId)}&direction=${direction}&depth=${depth}`),
  syncEndToEndLineage: () =>
    apiRequest<{
      totalExtractors: number;
      totalEdges: number;
      syncedAt: string;
      extractors: Array<{ extractorCode: string; displayName: string; description: string; order: number; edgeCount: number; status: string }>;
    }>('/api/v1/governance/lineage/sync', { method: 'POST' }),
  listLineageExtractors: () =>
    apiRequest<{
      items: Array<{ extractorCode: string; displayName: string; description: string; order: number }>;
    }>('/api/v1/governance/lineage/extractors'),
  listEndToEndAssetNodes: (assetType?: string, keyword?: string) => {
    const qs = new URLSearchParams();
    if (assetType && assetType !== 'ALL') qs.set('assetType', assetType);
    if (keyword) qs.set('keyword', keyword);
    const s = qs.toString();
    return apiRequest<{
      items: Array<{
        nodeId: string;
        assetType: string;
        displayName: string;
        layer: string;
        upstreamCount: number;
        downstreamCount: number;
      }>;
    }>(`/api/v1/governance/lineage/assets${s ? `?${s}` : ''}`);
  },
  traceEndToEndLineage: (nodeId: string, direction = 'BOTH', depth = 5, assetTypes?: string[]) => {
    const qs = new URLSearchParams({
      nodeId,
      direction,
      depth: String(depth),
    });
    if (assetTypes && assetTypes.length) {
      qs.set('assetTypes', assetTypes.join(','));
    }
    return apiRequest<{
      rootNode: string;
      rootAssetType: string;
      direction: string;
      depth: number;
      nodes: string[];
      nodeDetails: Array<{ id: string; assetType: string; displayName: string; layer: string; relation: string }>;
      edges: any[];
      assetTypeCounts: Record<string, number>;
      upstreamCount: number;
      downstreamCount: number;
    }>(`/api/v1/governance/lineage/end-to-end?${qs.toString()}`);
  },
  assessLineageChangeImpact: (body: { targetNodeId: string; changeType: string; depth?: number }) =>
    apiRequest<{
      targetNodeId: string;
      targetKind: string;
      changeType: string;
      depth: number;
      riskScore: number;
      riskLevel: 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW';
      totalImpactedAssets: number;
      impactedColumnCount: number;
      impactedColumns: string[];
      impactByType: Record<string, number>;
      impactedAssetsByType: Record<string, any[]>;
      impactedAssets: any[];
      affectedDqcRules: any[];
      affectedOwners: Array<{ owner: string; assetCount: number; assets: string[] }>;
      recommendations: string[];
      evaluatedAt: string;
    }>('/api/v1/governance/lineage/impact-assess', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  notifyLineageChangeImpact: (body: {
    targetNodeId: string;
    changeType: string;
    depth?: number;
    channelCode?: string;
    note?: string;
    sourceChangeId?: number;
  }) =>
    apiRequest<{
      targetNodeId: string;
      riskLevel: string;
      riskScore: number;
      totalImpactedAssets: number;
      affectedOwners: string[];
      channelCode: string;
      notifyStatus: string;
      notifyMessage: string;
    }>('/api/v1/governance/lineage/impact-notify', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  scanSchemaDriftImpacts: (limit = 20, autoNotify = false) =>
    apiRequest<{
      scannedCount: number;
      highRiskCount: number;
      notifiedCount: number;
      items: any[];
    }>(`/api/v1/governance/lineage/schema-drift-impacts?limit=${limit}&autoNotify=${autoNotify}`),
  listLineageImpactAlerts: (limit = 30) =>
    apiRequest<{ items: any[] }>(`/api/v1/governance/lineage/impact-alerts?limit=${limit}`),
  captureLineageSnapshot: (body?: { snapshotName?: string; triggerType?: string; createdBy?: string; note?: string }) =>
    apiRequest<{
      id: number;
      snapshotCode: string;
      snapshotName: string;
      triggerType: string;
      createdBy: string;
      nodeCount: number;
      edgeCount: number;
      summary: any;
      note: string;
      createdAt: string;
    }>('/api/v1/governance/lineage/snapshots', {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  listLineageSnapshots: (limit = 30) =>
    apiRequest<{
      items: Array<{
        id: number;
        snapshotCode: string;
        snapshotName: string;
        triggerType: string;
        createdBy: string;
        nodeCount: number;
        edgeCount: number;
        summary: any;
        note: string;
        createdAt: string;
      }>;
    }>(`/api/v1/governance/lineage/snapshots?limit=${limit}`),
  getLineageSnapshotGraph: (snapshotId: number, nodeId?: string, direction = 'BOTH', depth = 5) => {
    const qs = new URLSearchParams({ direction, depth: String(depth) });
    if (nodeId) qs.set('nodeId', nodeId);
    return apiRequest<{
      snapshotId: number;
      snapshotCode: string;
      snapshotName: string;
      capturedAt: string;
      rootNode: string;
      direction: string;
      depth: number;
      nodes: string[];
      edges: any[];
    }>(`/api/v1/governance/lineage/snapshots/${snapshotId}/graph?${qs.toString()}`);
  },
  diffLineageSnapshots: (baseSnapshotId: number, targetSnapshotId?: number) => {
    const qs = new URLSearchParams({ baseSnapshotId: String(baseSnapshotId) });
    if (targetSnapshotId) qs.set('targetSnapshotId', String(targetSnapshotId));
    return apiRequest<{
      baseSnapshot: any;
      targetSnapshot: any;
      summary: {
        addedEdgeCount: number;
        removedEdgeCount: number;
        modifiedEdgeCount: number;
        unchangedEdgeCount: number;
        addedNodeCount: number;
        removedNodeCount: number;
        hasDrift: boolean;
      };
      addedNodes: string[];
      removedNodes: string[];
      addedEdges: any[];
      removedEdges: any[];
      modifiedEdges: any[];
    }>(`/api/v1/governance/lineage/snapshots/diff?${qs.toString()}`);
  },
  getLineageObservabilityOverlay: (nodeIds: string[]) =>
    apiRequest<{
      summary: {
        totalNodes: number;
        healthyCount: number;
        warningCount: number;
        criticalCount: number;
        unknownCount: number;
      };
      nodes: Record<string, {
        nodeId: string;
        assetType: string;
        healthStatus: 'HEALTHY' | 'WARNING' | 'CRITICAL' | 'UNKNOWN';
        healthScore: number | null;
        dqcStatus?: string;
        dqcRuleCount?: number;
        dqcFailedCount?: number;
        syncStatus?: string;
        freshnessLagHours?: number;
        recentSchemaDriftCount?: number;
        issues: string[];
        badges: string[];
      }>;
      alerts: Array<{
        nodeId: string;
        assetType: string;
        healthStatus: string;
        healthScore: number;
        issues: string[];
      }>;
      evaluatedAt: string;
    }>('/api/v1/governance/lineage/observability-overlay', {
      method: 'POST',
      body: JSON.stringify({ nodeIds }),
    }),
  ingestOpenLineageEvents: (payload: any) =>
    apiRequest<{
      eventsProcessed: number;
      tableEdgesIngested: number;
      columnEdgesIngested: number;
      details: any[];
      receivedAt: string;
    }>('/api/v1/governance/lineage/openlineage/events', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  exportOpenLineageEvents: (nodeId?: string, direction = 'BOTH', depth = 5) => {
    const qs = new URLSearchParams({ direction, depth: String(depth) });
    if (nodeId) qs.set('nodeId', nodeId);
    return apiRequest<{
      specVersion: string;
      schemaURL: string;
      producer: string;
      scope: string;
      eventCount: number;
      exportedAt: string;
      events: any[];
    }>(`/api/v1/governance/lineage/openlineage/export?${qs.toString()}`);
  },
  listOpenLineageLogs: (limit = 30) =>
    apiRequest<{ items: any[] }>(`/api/v1/governance/lineage/openlineage/logs?limit=${limit}`),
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
  listDqcTemplates: () =>
    apiRequest<{ items: any[]; executors: string[] }>('/api/v1/governance/dqc/templates'),
  listDqcRules: (tableId?: number, dimension?: string) => {
    const qs = new URLSearchParams();
    if (tableId) qs.set('tableId', String(tableId));
    if (dimension) qs.set('dimension', dimension);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/governance/dqc/rules${s ? `?${s}` : ''}`);
  },
  createDqcRule: (body: any) =>
    apiRequest('/api/v1/governance/dqc/rules', { method: 'POST', body: JSON.stringify(body) }),
  updateDqcRule: (ruleId: number, body: any) =>
    apiRequest(`/api/v1/governance/dqc/rules/${ruleId}`, { method: 'PUT', body: JSON.stringify(body) }),
  toggleDqcRule: (ruleId: number, enabled: boolean) =>
    apiRequest(`/api/v1/governance/dqc/rules/${ruleId}/toggle`, {
      method: 'PATCH',
      body: JSON.stringify({ enabled }),
    }),
  deleteDqcRule: (ruleId: number) =>
    apiRequest(`/api/v1/governance/dqc/rules/${ruleId}`, { method: 'DELETE' }),
  dryRunDqcRule: (body: any, bizDate?: string) =>
    apiRequest<any>(
      `/api/v1/governance/dqc/rules/dry-run${bizDate ? `?bizDate=${encodeURIComponent(bizDate)}` : ''}`,
      { method: 'POST', body: JSON.stringify(body) }
    ),
  runSingleDqcRule: (ruleId: number, bizDate?: string) =>
    apiRequest<any>(
      `/api/v1/governance/dqc/rules/${ruleId}/run${bizDate ? `?bizDate=${encodeURIComponent(bizDate)}` : ''}`,
      { method: 'POST' }
    ),
  runDqcForTable: (tableId: number, bizDate?: string, throwOnBlock = false) => {
    const qs = new URLSearchParams({ throwOnBlock: String(throwOnBlock) });
    if (bizDate) qs.set('bizDate', bizDate);
    return apiRequest<{ results: any[] }>(`/api/v1/governance/dqc/run/${tableId}?${qs.toString()}`, {
      method: 'POST',
    });
  },
  listDqcLogs: (tableId?: number, limit = 50) => {
    const qs = new URLSearchParams({ limit: String(limit) });
    if (tableId) qs.set('tableId', String(tableId));
    return apiRequest<{ items: any[] }>(`/api/v1/governance/dqc/logs?${qs.toString()}`);
  },
  getDqcLogSamples: (logId: number) =>
    apiRequest<{
      logId: number;
      ruleCode: string;
      tableId: number;
      status: string;
      actualValue: number;
      expectedDesc: string;
      errorMessage: string;
      executedAt: string;
      sampleCount: number;
      columns: string[];
      rows: Record<string, any>[];
    }>(`/api/v1/governance/dqc/logs/${logId}/samples`),
  profileDqcTable: (tableId: number, body?: { bizDate?: string; partitionExpr?: string }) =>
    apiRequest<{
      snapshotId: number;
      tableId: number;
      fullTable: string;
      engineType: string;
      rowCount: number;
      columnCount: number;
      columns: any[];
      recommendations: any[];
      profiledAt: string;
    }>(`/api/v1/governance/dqc/profile/${tableId}`, {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  getLatestDqcProfile: (tableId: number) =>
    apiRequest<any>(`/api/v1/governance/dqc/profile/${tableId}/latest`),
  adoptDqcRecommendations: (tableId: number, rules: any[]) =>
    apiRequest<{
      tableId: number;
      createdCount: number;
      skippedCount: number;
      createdRules: any[];
      skippedRules: any[];
    }>(`/api/v1/governance/dqc/profile/${tableId}/adopt`, {
      method: 'POST',
      body: JSON.stringify(rules),
    }),
  getDqcDashboard: (days = 30) =>
    apiRequest<{
      summary: any;
      dimensions: any[];
      byLayer: any[];
      byDomain: any[];
      dailyTrend: any[];
      tableRankings: any[];
      evaluatedAt: string;
    }>(`/api/v1/governance/dqc/dashboard?days=${days}`),
  getDqcRuleTrend: (ruleId: number, limit = 30) =>
    apiRequest<{
      ruleId: number;
      ruleCode: string;
      ruleName: string;
      tableId: number;
      dimension: string;
      thresholdMode: string;
      thresholdExpr: string;
      severity: string;
      pointCount: number;
      points: any[];
    }>(`/api/v1/governance/dqc/rules/${ruleId}/trend?limit=${limit}`),
  listDqcIncidents: (params?: { status?: string; severity?: string; tableId?: number; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.status) qs.set('status', params.status);
    if (params?.severity) qs.set('severity', params.severity);
    if (params?.tableId) qs.set('tableId', String(params.tableId));
    if (params?.limit) qs.set('limit', String(params.limit));
    const s = qs.toString();
    return apiRequest<{ summary: any; items: any[] }>(`/api/v1/governance/dqc/incidents${s ? `?${s}` : ''}`);
  },
  getDqcIncidentDetail: (incidentId: number) =>
    apiRequest<any>(`/api/v1/governance/dqc/incidents/${incidentId}`),
  transitionDqcIncident: (
    incidentId: number,
    body: { status: string; assignee?: string; resolutionNote?: string }
  ) =>
    apiRequest<any>(`/api/v1/governance/dqc/incidents/${incidentId}/transition`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  rerunDqcIncident: (incidentId: number, body?: { bizDate?: string; operator?: string }) =>
    apiRequest<{ passed: boolean; checkResult: any; incident: any }>(
      `/api/v1/governance/dqc/incidents/${incidentId}/rerun`,
      { method: 'POST', body: JSON.stringify(body || {}) }
    ),
  listDqcPlans: () => apiRequest<{ items: any[] }>('/api/v1/governance/dqc/plans'),
  createDqcPlan: (body: any) =>
    apiRequest<any>('/api/v1/governance/dqc/plans', { method: 'POST', body: JSON.stringify(body) }),
  updateDqcPlan: (planId: number, body: any) =>
    apiRequest<any>(`/api/v1/governance/dqc/plans/${planId}`, { method: 'PUT', body: JSON.stringify(body) }),
  toggleDqcPlan: (planId: number, enabled: boolean) =>
    apiRequest<any>(`/api/v1/governance/dqc/plans/${planId}/toggle`, {
      method: 'PATCH',
      body: JSON.stringify({ enabled }),
    }),
  deleteDqcPlan: (planId: number) =>
    apiRequest<any>(`/api/v1/governance/dqc/plans/${planId}`, { method: 'DELETE' }),
  runDqcPlanNow: (planId: number) =>
    apiRequest<any>(`/api/v1/governance/dqc/plans/${planId}/run`, { method: 'POST' }),
  listMaskingStrategies: () =>
    apiRequest<{
      items: Array<{ code: string; displayName: string; samplePreview: string; strictness: number }>;
    }>('/api/v1/governance/security/strategies'),
  listRlsPolicies: (modelCode?: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/governance/security/rls${modelCode ? `?modelCode=${encodeURIComponent(modelCode)}` : ''}`),
  createRlsPolicy: (body: any) =>
    apiRequest('/api/v1/governance/security/rls', { method: 'POST', body: JSON.stringify(body) }),
  updateRlsPolicy: (id: number, body: any) =>
    apiRequest(`/api/v1/governance/security/rls/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  toggleRlsPolicy: (id: number, enabled: boolean) =>
    apiRequest(`/api/v1/governance/security/rls/${id}/toggle`, {
      method: 'PATCH',
      body: JSON.stringify({ enabled }),
    }),
  deleteRlsPolicy: (id: number) =>
    apiRequest(`/api/v1/governance/security/rls/${id}`, { method: 'DELETE' }),
  listClsPolicies: () => apiRequest<{ items: any[] }>('/api/v1/governance/security/cls'),
  createClsPolicy: (body: any) =>
    apiRequest('/api/v1/governance/security/cls', { method: 'POST', body: JSON.stringify(body) }),
  updateClsPolicy: (id: number, body: any) =>
    apiRequest(`/api/v1/governance/security/cls/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  toggleClsPolicy: (id: number, enabled: boolean) =>
    apiRequest(`/api/v1/governance/security/cls/${id}/toggle`, {
      method: 'PATCH',
      body: JSON.stringify({ enabled }),
    }),
  deleteClsPolicy: (id: number) =>
    apiRequest(`/api/v1/governance/security/cls/${id}`, { method: 'DELETE' }),
  simulateSqlSecurity: (body: { datasourceCode: string; sql: string; roleCode: string; userId?: string; maxRows?: number }) =>
    apiRequest<{
      datasourceCode: string;
      sql: string;
      roles: string[];
      columns: string[];
      baselineRows: any[];
      controlledRows: any[];
      maskedColumns: string[];
      appliedPolicies: Record<string, string>;
    }>('/api/v1/governance/security/simulate-sql', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  listSensitiveDetectors: () =>
    apiRequest<{
      items: Array<{ code: string; displayName: string; category: string; defaultLevel: string; recommendedMask: string }>;
    }>('/api/v1/governance/security/discovery/detectors'),
  getSensitiveDiscoverySummary: () =>
    apiRequest<{
      totalColumns: number;
      sensitiveColumns: number;
      highRiskColumns: number;
      levelDistribution: Record<string, number>;
      resultStatusCounts: Record<string, number>;
      byCategory: any[];
      detectorCount: number;
    }>('/api/v1/governance/security/discovery/summary'),
  runSensitiveDiscoveryScan: (body?: { tableId?: number; sampleSize?: number; operator?: string }) =>
    apiRequest<{
      taskId: number;
      taskName: string;
      scopeType: string;
      scannedTables: number;
      scannedColumns: number;
      matchedColumns: number;
      items: any[];
      finishedAt: string;
    }>('/api/v1/governance/security/discovery/scan', {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }, LONG_TASK_TIMEOUT_MS),
  listSensitiveDiscoveryTasks: (limit = 20) =>
    apiRequest<{ items: any[] }>(`/api/v1/governance/security/discovery/tasks?limit=${limit}`),
  listSensitiveDiscoveryResults: (params?: {
    taskId?: number;
    tableId?: number;
    status?: string;
    suggestedLevel?: string;
    category?: string;
  }) => {
    const qs = new URLSearchParams();
    if (params?.taskId) qs.set('taskId', String(params.taskId));
    if (params?.tableId) qs.set('tableId', String(params.tableId));
    if (params?.status && params.status !== 'ALL') qs.set('status', params.status);
    if (params?.suggestedLevel && params.suggestedLevel !== 'ALL') qs.set('suggestedLevel', params.suggestedLevel);
    if (params?.category && params.category !== 'ALL') qs.set('category', params.category);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/governance/security/discovery/results${s ? `?${s}` : ''}`);
  },
  confirmSensitiveDiscoveryResults: (body: {
    resultIds: number[];
    overrideLevel?: string;
    autoCreateClsPolicy?: boolean;
    clsRoleCode?: string;
    operator?: string;
  }) =>
    apiRequest<{ confirmedCount: number; updatedColumnIds: number[]; createdClsPolicies: number }>(
      '/api/v1/governance/security/discovery/results/confirm',
      { method: 'POST', body: JSON.stringify(body) }
    ),
  ignoreSensitiveDiscoveryResults: (body: { resultIds: number[]; operator?: string }) =>
    apiRequest<{ ignoredCount: number }>('/api/v1/governance/security/discovery/results/ignore', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  listSecurityTempGrants: (params?: { status?: string; granteeId?: string; assetUrn?: string }) => {
    const qs = new URLSearchParams();
    if (params?.status && params.status !== 'ALL') qs.set('status', params.status);
    if (params?.granteeId) qs.set('granteeId', params.granteeId);
    if (params?.assetUrn) qs.set('assetUrn', params.assetUrn);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/governance/security/grants${s ? `?${s}` : ''}`);
  },
  getSecurityTempGrantSummary: () =>
    apiRequest<{
      activeCount: number;
      expiringSoonCount: number;
      expiredCount: number;
      revokedCount: number;
      fromCatalogCount: number;
    }>('/api/v1/governance/security/grants/summary'),
  createSecurityTempGrant: (body: {
    granteeType: 'USER' | 'ROLE';
    granteeId: string;
    assetUrn?: string;
    assetName?: string;
    targetResource?: string;
    targetColumn?: string;
    grantType: string;
    expireDays?: number;
    expireHours?: number;
    reason?: string;
  }) =>
    apiRequest<any>('/api/v1/governance/security/grants', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  extendSecurityTempGrant: (id: number, extraDays = 7) =>
    apiRequest<any>(`/api/v1/governance/security/grants/${id}/extend`, {
      method: 'POST',
      body: JSON.stringify({ extraDays }),
    }),
  revokeSecurityTempGrant: (id: number, reason?: string) =>
    apiRequest<any>(`/api/v1/governance/security/grants/${id}/revoke`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),
  sweepExpiredSecurityGrants: () =>
    apiRequest<{ expiredCount: number }>('/api/v1/governance/security/grants/sweep-expired', {
      method: 'POST',
    }),
  getSecurityAuditDashboard: (days = 7) =>
    apiRequest<{
      windowDays: number;
      totalEvents: number;
      highRiskEvents: number;
      alertsTriggered: number;
      uniqueUsers: number;
      totalRowsAccessed: number;
      byRiskLevel: any[];
      byChannel: any[];
      topUsers: any[];
      topResources: any[];
    }>(`/api/v1/governance/security/audit/dashboard?days=${days}`),
  listSecurityAuditLogs: (params?: { riskLevel?: string; userId?: string; channel?: string; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.riskLevel && params.riskLevel !== 'ALL') qs.set('riskLevel', params.riskLevel);
    if (params?.userId) qs.set('userId', params.userId);
    if (params?.channel && params.channel !== 'ALL') qs.set('channel', params.channel);
    if (params?.limit) qs.set('limit', String(params.limit));
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/governance/security/audit/logs${s ? `?${s}` : ''}`);
  },
  simulateSecurityRisk: (body?: {
    userId?: string;
    roleCode?: string;
    channel?: string;
    targetResource?: string;
    rowCount?: number;
  }) =>
    apiRequest<any>('/api/v1/governance/security/audit/simulate-risk', {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  embedSecurityWatermark: (body: { text: string; userId: string; roleCode: string; resourceName: string }) =>
    apiRequest<{
      traceId: string;
      codec: string;
      payload: string;
      watermarkedText: string;
      visibleLength: number;
      totalLength: number;
      invisibleCharCount: number;
    }>('/api/v1/governance/security/watermark/embed', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  traceSecurityWatermark: (leakedText: string) =>
    apiRequest<{
      detected: boolean;
      traceId?: string;
      payload?: string;
      parsed?: Record<string, string>;
      issuanceRecord?: any;
      cleanText: string;
      message?: string;
    }>('/api/v1/governance/security/watermark/trace', {
      method: 'POST',
      body: JSON.stringify({ leakedText }),
    }),
  listSecurityWatermarkLogs: (limit = 20) =>
    apiRequest<{ items: any[] }>(`/api/v1/governance/security/watermark/logs?limit=${limit}`),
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
  runWorkflow: (code: string, opts?: { async?: boolean; skipDependencies?: boolean }) => {
    const qs = new URLSearchParams();
    if (opts?.async) qs.set('async', 'true');
    if (opts?.skipDependencies) qs.set('skipDependencies', 'true');
    const s = qs.toString();
    return apiRequest<any>(
      `/api/v1/workflows/${encodeURIComponent(code)}/run${s ? `?${s}` : ''}`,
      { method: 'POST' },
      opts?.async ? DEFAULT_TIMEOUT_MS : LONG_TASK_TIMEOUT_MS
    );
  },
  listWorkflowInstances: (code: string) => apiRequest<{ items: any[] }>(`/api/v1/workflows/${encodeURIComponent(code)}/instances`),
  getWorkflowInstance: (id: number) => apiRequest<any>(`/api/v1/workflows/instances/${id}`),
  stopWorkflowInstance: (id: number) => apiRequest<any>(`/api/v1/workflows/instances/${id}/stop`, { method: 'POST' }),
  forceRunWorkflowInstance: (id: number) => apiRequest<any>(`/api/v1/workflows/instances/${id}/force-run`, { method: 'POST' }),
  listWorkflowDependencies: (code: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/workflows/${encodeURIComponent(code)}/dependencies`),
  saveWorkflowDependencies: (code: string, items: any[]) =>
    apiRequest<{ items: any[] }>(`/api/v1/workflows/${encodeURIComponent(code)}/dependencies`, {
      method: 'PUT',
      body: JSON.stringify({ items }),
    }),
  scanWaitingWorkflows: () => apiRequest<{ resumedCount: number }>('/api/v1/workflows/waiting/scan', { method: 'POST' }),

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
  startEtlStream: (
    code: string,
    body?: { flushIntervalMs?: number; pollIntervalMs?: number; channelCapacity?: number }
  ) =>
    apiRequest<any>(`/api/v1/etl/transforms/${encodeURIComponent(code)}/stream/start`, {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  stopEtlStream: (code: string) =>
    apiRequest<any>(`/api/v1/etl/transforms/${encodeURIComponent(code)}/stream/stop`, { method: 'POST' }),
  getEtlStreamStatus: (code: string) =>
    apiRequest<any>(`/api/v1/etl/transforms/${encodeURIComponent(code)}/stream/status`),
  listRunningEtlStreams: () => apiRequest<{ items: any[] }>('/api/v1/etl/streams/running'),
  listEtlCheckpoints: (transformCode?: string) =>
    apiRequest<{ items: any[] }>(
      `/api/v1/etl/checkpoints${transformCode ? `?transformCode=${encodeURIComponent(transformCode)}` : ''}`
    ),
  resetEtlCheckpoint: (code: string) =>
    apiRequest<{ transformCode: string; deletedCheckpoints: number }>(
      `/api/v1/etl/checkpoints/${encodeURIComponent(code)}`,
      { method: 'DELETE' }
    ),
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

  // 中国式报表引擎 M1（服务端持久化、发布态按权限渲染、原生 .xlsx 导出）
  listReports: (keyword?: string, status?: string) => {
    const qs = new URLSearchParams();
    if (keyword) qs.set('keyword', keyword);
    if (status) qs.set('status', status);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/reports${s ? `?${s}` : ''}`);
  },
  getReport: (reportId: string) =>
    apiRequest<any>(`/api/v1/reports/${encodeURIComponent(reportId)}`),
  saveReportDraft: (body: any) =>
    apiRequest<any>('/api/v1/reports', { method: 'POST', body: JSON.stringify(body) }),
  deleteReport: (reportId: string) =>
    apiRequest<{ reportId: string; deleted: boolean }>(`/api/v1/reports/${encodeURIComponent(reportId)}`, {
      method: 'DELETE',
    }),
  publishReport: (reportId: string, changeLog = '') =>
    apiRequest<any>(`/api/v1/reports/${encodeURIComponent(reportId)}/publish`, {
      method: 'POST',
      body: JSON.stringify({ changeLog }),
    }),
  listReportVersions: (reportId: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/reports/${encodeURIComponent(reportId)}/versions`),
  rollbackReportVersion: (reportId: string, versionNo: number) =>
    apiRequest<any>(`/api/v1/reports/${encodeURIComponent(reportId)}/rollback/${versionNo}`, {
      method: 'POST',
    }),
  renderReportDraft: (
    reportId: string,
    body: { specOverride?: any; params?: Record<string, any>; sheetIndex?: number; pageNo?: number; pageSize?: number },
    headers?: Record<string, string>
  ) =>
    apiRequest<any>(`/api/v1/reports/${encodeURIComponent(reportId)}/render`, {
      method: 'POST',
      headers,
      body: JSON.stringify(body),
    }),
  getPublishedReportMeta: (shortCode: string) =>
    apiRequest<any>(`/api/v1/reports/pub/${encodeURIComponent(shortCode)}`),
  renderPublishedReport: (
    shortCode: string,
    body: { params?: Record<string, any>; sheetIndex?: number; pageNo?: number; pageSize?: number },
    headers?: Record<string, string>
  ) =>
    apiRequest<any>(`/api/v1/reports/pub/${encodeURIComponent(shortCode)}/render`, {
      method: 'POST',
      headers,
      body: JSON.stringify(body),
    }),
  listReportFunctions: () =>
    apiRequest<{ items: Array<{ name: string; description: string }> }>('/api/v1/reports/meta/functions'),
  listReportPlugins: () =>
    apiRequest<{
      datasetProviders: string[];
      exportRenderers: string[];
      cellWidgets: string[];
      functions: Array<{ name: string; description: string }>;
    }>('/api/v1/reports/meta/plugins'),
  listReportAuditLogs: (reportId: string, limit = 30) =>
    apiRequest<{ items: any[] }>(`/api/v1/reports/${encodeURIComponent(reportId)}/audit-logs?limit=${limit}`),
  exportReportFile: async (
    opts: {
      format: 'XLSX' | 'PDF';
      reportId?: string;
      shortCode?: string;
      fileName: string;
      specOverride?: any;
      params?: Record<string, any>;
    },
    headers?: Record<string, string>
  ) => {
    const fmt = opts.format || 'XLSX';
    const ext = fmt === 'PDF' ? '.pdf' : '.xlsx';
    const url = opts.shortCode
      ? `/api/v1/reports/pub/${encodeURIComponent(opts.shortCode)}/export?format=${fmt}`
      : `/api/v1/reports/${encodeURIComponent(opts.reportId || '')}/export?format=${fmt}`;
    const resp = await fetch(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'X-DMP-Env': getActiveEnv(),
        ...(headers || {}),
      },
      body: JSON.stringify({ specOverride: opts.specOverride, params: opts.params || {} }),
    });
    if (!resp.ok) {
      const txt = await resp.text();
      throw new Error(`导出 ${ext} 失败 (${resp.status}): ${txt.slice(0, 120)}`);
    }
    const blob = await resp.blob();
    const blobUrl = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = blobUrl;
    a.download = `${opts.fileName || 'report'}${ext}`;
    a.click();
    URL.revokeObjectURL(blobUrl);
  },
  exportReportXlsx: async (
    opts: { reportId?: string; shortCode?: string; fileName: string; specOverride?: any; params?: Record<string, any> },
    headers?: Record<string, string>
  ) => {
    return dmpApi.exportReportFile({ ...opts, format: 'XLSX' }, headers);
  },

  // 中国式报表引擎 M5（异步大表导出任务中心 + Quartz 定时推送订阅）
  submitAsyncReportExport: (
    reportId: string,
    body: { format: 'XLSX' | 'PDF'; specOverride?: any; params?: Record<string, any> },
    headers?: Record<string, string>
  ) =>
    apiRequest<any>(
      `/api/v1/reports/${encodeURIComponent(reportId)}/exports?format=${encodeURIComponent(body.format || 'XLSX')}`,
      {
        method: 'POST',
        headers,
        body: JSON.stringify(body),
      }
    ),
  submitPublishedAsyncReportExport: (
    shortCode: string,
    body: { format: 'XLSX' | 'PDF'; params?: Record<string, any> },
    headers?: Record<string, string>
  ) =>
    apiRequest<any>(
      `/api/v1/reports/pub/${encodeURIComponent(shortCode)}/exports?format=${encodeURIComponent(body.format || 'XLSX')}`,
      {
        method: 'POST',
        headers,
        body: JSON.stringify(body),
      }
    ),
  listReportExports: (reportId?: string, limit = 30) => {
    const qs = new URLSearchParams({ limit: String(limit) });
    if (reportId) qs.set('reportId', reportId);
    return apiRequest<{ items: any[] }>(`/api/v1/reports/exports?${qs.toString()}`);
  },
  getReportExport: (taskId: string) =>
    apiRequest<any>(`/api/v1/reports/exports/${encodeURIComponent(taskId)}`),
  deleteReportExport: (taskId: string) =>
    apiRequest<{ taskId: string; deleted: boolean }>(`/api/v1/reports/exports/${encodeURIComponent(taskId)}`, {
      method: 'DELETE',
    }),

  listReportSubscriptions: (reportId?: string) => {
    const qs = new URLSearchParams();
    if (reportId) qs.set('reportId', reportId);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/reports/subscriptions${s ? `?${s}` : ''}`);
  },
  saveReportSubscription: (body: {
    subId?: string;
    subName: string;
    reportId: string;
    cronExpression: string;
    exportFormat: 'XLSX' | 'PDF';
    channelCode: string;
    viewerRole: string;
    params?: Record<string, any>;
    enabled: boolean;
  }) =>
    apiRequest<any>('/api/v1/reports/subscriptions', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  toggleReportSubscription: (subId: string, enabled: boolean) =>
    apiRequest<any>(`/api/v1/reports/subscriptions/${encodeURIComponent(subId)}/toggle`, {
      method: 'POST',
      body: JSON.stringify({ enabled }),
    }),
  triggerReportSubscription: (subId: string) =>
    apiRequest<any>(
      `/api/v1/reports/subscriptions/${encodeURIComponent(subId)}/trigger`,
      { method: 'POST' },
      LONG_TASK_TIMEOUT_MS
    ),
  deleteReportSubscription: (subId: string) =>
    apiRequest<{ subId: string; deleted: boolean }>(
      `/api/v1/reports/subscriptions/${encodeURIComponent(subId)}`,
      { method: 'DELETE' }
    ),
  listReportPushLogs: (opts?: { reportId?: string; subId?: string; limit?: number }) => {
    const qs = new URLSearchParams({ limit: String(opts?.limit || 30) });
    if (opts?.reportId) qs.set('reportId', opts.reportId);
    if (opts?.subId) qs.set('subId', opts.subId);
    return apiRequest<{ items: any[] }>(`/api/v1/reports/subscriptions/logs?${qs.toString()}`);
  },

  // 组件化数据看板（Phase 1：多看板管理、声明式 Schema 持久化、发布与只读短链）
  listDashboards: () => apiRequest<{ items: any[] }>('/api/v1/dashboards'),
  getDashboard: (dashboardId: string) =>
    apiRequest<any>(`/api/v1/dashboards/${encodeURIComponent(dashboardId)}`),
  saveDashboard: (body: any) =>
    apiRequest<any>('/api/v1/dashboards', { method: 'POST', body: JSON.stringify(body) }),
  publishDashboard: (dashboardId: string, status: 'PUBLISHED' | 'DRAFT' = 'PUBLISHED') =>
    apiRequest<any>(`/api/v1/dashboards/${encodeURIComponent(dashboardId)}/publish`, {
      method: 'POST',
      body: JSON.stringify({ status }),
    }),
  cloneDashboard: (dashboardId: string) =>
    apiRequest<any>(`/api/v1/dashboards/${encodeURIComponent(dashboardId)}/clone`, {
      method: 'POST',
    }),
  deleteDashboard: (dashboardId: string) =>
    apiRequest<{ dashboardId: string; deleted: boolean }>(
      `/api/v1/dashboards/${encodeURIComponent(dashboardId)}`,
      { method: 'DELETE' }
    ),
  getPublishedDashboard: (shortCode: string) =>
    apiRequest<any>(`/api/v1/dashboards/pub/${encodeURIComponent(shortCode)}`),
  listDashboardSubscriptions: (dashboardId?: string) => {
    const qs = dashboardId ? `?dashboardId=${encodeURIComponent(dashboardId)}` : '';
    return apiRequest<{ items: any[] }>(`/api/v1/dashboards/subscriptions${qs}`);
  },
  saveDashboardSubscription: (body: {
    subId?: string;
    subName: string;
    dashboardId: string;
    cronExpression: string;
    channelCode: string;
    viewerRole: string;
    notifyMode: 'ALWAYS' | 'ALERT_ONLY';
    enabled: boolean;
  }) =>
    apiRequest<any>('/api/v1/dashboards/subscriptions', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  toggleDashboardSubscription: (subId: string, enabled: boolean) =>
    apiRequest<any>(`/api/v1/dashboards/subscriptions/${encodeURIComponent(subId)}/toggle`, {
      method: 'POST',
      body: JSON.stringify({ enabled }),
    }),
  triggerDashboardSubscription: (subId: string, alertSummary?: string) =>
    apiRequest<any>(`/api/v1/dashboards/subscriptions/${encodeURIComponent(subId)}/trigger`, {
      method: 'POST',
      body: JSON.stringify(alertSummary ? { alertSummary } : {}),
    }),
  deleteDashboardSubscription: (subId: string) =>
    apiRequest<{ subId: string; deleted: boolean }>(
      `/api/v1/dashboards/subscriptions/${encodeURIComponent(subId)}`,
      { method: 'DELETE' }
    ),
  listDashboardPushLogs: (dashboardId?: string, limit = 30) => {
    const qs = new URLSearchParams({ limit: String(limit) });
    if (dashboardId) qs.set('dashboardId', dashboardId);
    return apiRequest<{ items: any[] }>(`/api/v1/dashboards/subscriptions/logs?${qs.toString()}`);
  },

  // 数据服务 API 工厂与动态开放网关（第 1 项）
  listDataServiceApis: (params?: { keyword?: string; groupName?: string; status?: string; sourceMode?: string }) => {
    const qs = new URLSearchParams();
    if (params?.keyword) qs.set('keyword', params.keyword);
    if (params?.groupName && params.groupName !== 'ALL') qs.set('groupName', params.groupName);
    if (params?.status && params.status !== 'ALL') qs.set('status', params.status);
    if (params?.sourceMode && params.sourceMode !== 'ALL') qs.set('sourceMode', params.sourceMode);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/data-service/apis${s ? `?${s}` : ''}`);
  },
  getDataServiceApi: (apiId: string) =>
    apiRequest<any>(`/api/v1/data-service/apis/${encodeURIComponent(apiId)}`),
  saveDataServiceApi: (body: any) =>
    apiRequest<any>('/api/v1/data-service/apis', { method: 'POST', body: JSON.stringify(body) }),
  changeDataServiceApiStatus: (apiId: string, status: 'DRAFT' | 'PUBLISHED' | 'OFFLINE') =>
    apiRequest<any>(`/api/v1/data-service/apis/${encodeURIComponent(apiId)}/status`, {
      method: 'POST',
      body: JSON.stringify({ status }),
    }),
  listDataServiceApiVersions: (apiId: string) =>
    apiRequest<{ items: any[] }>(`/api/v1/data-service/apis/${encodeURIComponent(apiId)}/versions`),
  rollbackDataServiceApi: (apiId: string, versionNo: number) =>
    apiRequest<any>(`/api/v1/data-service/apis/${encodeURIComponent(apiId)}/rollback/${versionNo}`, {
      method: 'POST',
    }),
  deleteDataServiceApi: (apiId: string) =>
    apiRequest<{ apiId: string; deleted: boolean }>(
      `/api/v1/data-service/apis/${encodeURIComponent(apiId)}`,
      { method: 'DELETE' }
    ),
  parseDataServiceSqlParams: (sql: string) =>
    apiRequest<{ params: any[] }>('/api/v1/data-service/apis/parse-sql-params', {
      method: 'POST',
      body: JSON.stringify({ sql }),
    }),
  testDataServiceApi: (apiId: string, body: { params?: Record<string, any>; viewerRole?: string }) =>
    apiRequest<any>(`/api/v1/data-service/apis/${encodeURIComponent(apiId)}/test`, {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  clearDataServiceApiCache: (apiId: string) =>
    apiRequest<{ apiId: string; evicted: number }>(
      `/api/v1/data-service/apis/${encodeURIComponent(apiId)}/cache/clear`,
      { method: 'POST' }
    ),
  listDataServiceApps: (keyword?: string) => {
    const qs = keyword ? `?keyword=${encodeURIComponent(keyword)}` : '';
    return apiRequest<{ items: any[] }>(`/api/v1/data-service/apps${qs}`);
  },
  saveDataServiceApp: (body: any) =>
    apiRequest<any>('/api/v1/data-service/apps', { method: 'POST', body: JSON.stringify(body) }),
  rotateDataServiceAppSecret: (appId: string) =>
    apiRequest<any>(`/api/v1/data-service/apps/${encodeURIComponent(appId)}/rotate-secret`, {
      method: 'POST',
    }),
  changeDataServiceAppStatus: (appId: string, status: 'ACTIVE' | 'DISABLED') =>
    apiRequest<any>(`/api/v1/data-service/apps/${encodeURIComponent(appId)}/status`, {
      method: 'POST',
      body: JSON.stringify({ status }),
    }),
  deleteDataServiceApp: (appId: string) =>
    apiRequest<{ appId: string; deleted: boolean }>(
      `/api/v1/data-service/apps/${encodeURIComponent(appId)}`,
      { method: 'DELETE' }
    ),
  listDataServiceGrants: (params?: { apiId?: string; appId?: string }) => {
    const qs = new URLSearchParams();
    if (params?.apiId) qs.set('apiId', params.apiId);
    if (params?.appId) qs.set('appId', params.appId);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/data-service/grants${s ? `?${s}` : ''}`);
  },
  saveDataServiceGrants: (body: any) =>
    apiRequest<any>('/api/v1/data-service/grants', { method: 'POST', body: JSON.stringify(body) }),
  getDataServiceOpenApiSpec: async (params?: { apiId?: string; includeDraft?: boolean }) => {
    const qs = new URLSearchParams();
    if (params?.apiId) qs.set('apiId', params.apiId);
    if (params?.includeDraft) qs.set('includeDraft', 'true');
    const s = qs.toString();
    const resp = await fetch(`/api/v1/data-service/openapi.json${s ? `?${s}` : ''}`, {
      headers: { 'X-DMP-Env': getActiveEnv() },
    });
    if (!resp.ok) throw new Error(`导出 OpenAPI 规范失败 (${resp.status})`);
    return resp.json();
  },
  getDataServiceApiDoc: (apiId: string) =>
    apiRequest<{ apiId: string; openApiSpec: any; markdownDoc: string; sampleResponse: any }>(
      `/api/v1/data-service/apis/${encodeURIComponent(apiId)}/doc`
    ),
  mockDataServiceApi: (apiId: string, body?: { pageNo?: number; pageSize?: number; mockData?: string }) =>
    apiRequest<any>(`/api/v1/data-service/apis/${encodeURIComponent(apiId)}/mock`, {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  getDataServiceMonitorOverview: (params?: { hours?: number; apiId?: string; appId?: string }) => {
    const qs = new URLSearchParams();
    if (params?.hours) qs.set('hours', String(params.hours));
    if (params?.apiId) qs.set('apiId', params.apiId);
    if (params?.appId) qs.set('appId', params.appId);
    const s = qs.toString();
    return apiRequest<any>(`/api/v1/data-service/monitor/overview${s ? `?${s}` : ''}`);
  },
  listDataServiceMonitorLogs: (params?: { apiId?: string; appId?: string; outcome?: string; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.apiId) qs.set('apiId', params.apiId);
    if (params?.appId) qs.set('appId', params.appId);
    if (params?.outcome) qs.set('outcome', params.outcome);
    if (params?.limit) qs.set('limit', String(params.limit));
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/data-service/monitor/logs${s ? `?${s}` : ''}`);
  },
  listDataServiceSlaRules: () =>
    apiRequest<{ items: any[] }>('/api/v1/data-service/monitor/sla/rules'),
  saveDataServiceSlaRule: (body: any) =>
    apiRequest<any>('/api/v1/data-service/monitor/sla/rules', {
      method: 'POST',
      body: JSON.stringify(body),
    }),
  deleteDataServiceSlaRule: (ruleId: string) =>
    apiRequest<{ ruleId: string; deleted: boolean }>(
      `/api/v1/data-service/monitor/sla/rules/${encodeURIComponent(ruleId)}`,
      { method: 'DELETE' }
    ),
  evaluateDataServiceSla: () =>
    apiRequest<{ checkedRules: number; triggeredCount: number; events: any[] }>(
      '/api/v1/data-service/monitor/sla/evaluate',
      { method: 'POST' }
    ),
  listDataServiceSlaEvents: (limit = 50) =>
    apiRequest<{ items: any[] }>(`/api/v1/data-service/monitor/sla/events?limit=${limit}`),
  callOpenDataApi: (
    apiPath: string,
    method: 'GET' | 'POST',
    params: Record<string, any>,
    headers?: Record<string, string>
  ) => {
    const cleanPath = apiPath.startsWith('/') ? apiPath : `/${apiPath}`;
    if (method === 'GET') {
      const qs = new URLSearchParams();
      for (const [k, v] of Object.entries(params || {})) {
        if (v !== undefined && v !== null && String(v).trim() !== '') {
          qs.set(k, String(v));
        }
      }
      const s = qs.toString();
      return apiRequest<any>(`/api/open${cleanPath}${s ? `?${s}` : ''}`, { method: 'GET', headers });
    }
    return apiRequest<any>(`/api/open${cleanPath}`, {
      method: 'POST',
      headers,
      body: JSON.stringify(params || {}),
    });
  },

  // 物理数仓建模（Phase 1：分层规范、物理表设计、逆向导入、合规检查、多方言 DDL 与物化）
  listModelingLayers: () => apiRequest<{ items: any[] }>('/api/v1/modeling/layers'),
  updateModelingLayer: (layerCode: string, body: any) =>
    apiRequest<any>(`/api/v1/modeling/layers/${encodeURIComponent(layerCode)}`, {
      method: 'PUT',
      body: JSON.stringify(body),
    }),
  listModelingDomains: () => apiRequest<{ items: any[] }>('/api/v1/modeling/domains'),
  listModelingTables: (params?: { layerCode?: string; domainCode?: string; status?: string; keyword?: string }) => {
    const qs = new URLSearchParams();
    if (params?.layerCode) qs.set('layerCode', params.layerCode);
    if (params?.domainCode) qs.set('domainCode', params.domainCode);
    if (params?.status) qs.set('status', params.status);
    if (params?.keyword) qs.set('keyword', params.keyword);
    const s = qs.toString();
    return apiRequest<{ items: any[] }>(`/api/v1/modeling/tables${s ? `?${s}` : ''}`);
  },
  getModelingTable: (id: number) => apiRequest<any>(`/api/v1/modeling/tables/${id}`),
  createModelingTable: (body: any) =>
    apiRequest<any>('/api/v1/modeling/tables', { method: 'POST', body: JSON.stringify(body) }),
  updateModelingTable: (id: number, body: any) =>
    apiRequest<any>(`/api/v1/modeling/tables/${id}`, { method: 'PUT', body: JSON.stringify(body) }),
  deleteModelingTable: (id: number) =>
    apiRequest<{ deleted: number }>(`/api/v1/modeling/tables/${id}`, { method: 'DELETE' }),
  reverseImportModelingTable: (tableAssetId: number) =>
    apiRequest<any>('/api/v1/modeling/tables/reverse-import', {
      method: 'POST',
      body: JSON.stringify({ tableAssetId }),
    }),
  validateModelingTable: (id: number) =>
    apiRequest<{ score: number; passed: boolean; issueCount: number; issues: any[] }>(
      `/api/v1/modeling/tables/${id}/validate`,
      { method: 'POST' }
    ),
  previewModelingDdl: (id: number, dialect?: string) =>
    apiRequest<any>(`/api/v1/modeling/tables/${id}/ddl${dialect ? `?dialect=${encodeURIComponent(dialect)}` : ''}`),
  materializeModelingTable: (id: number, body?: { mode?: 'CREATE' | 'ALTER'; changeLog?: string }) =>
    apiRequest<any>(`/api/v1/modeling/tables/${id}/materialize`, {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  listModelingVersions: (id: number) =>
    apiRequest<{ items: any[] }>(`/api/v1/modeling/tables/${id}/versions`),
  generateModelingDqc: (id: number) =>
    apiRequest<{
      designId: number;
      tableId: number;
      tableCode: string;
      createdCount: number;
      skippedCount: number;
      createdRules: any[];
      skippedRuleCodes: string[];
    }>(`/api/v1/modeling/tables/${id}/generate-dqc`, { method: 'POST' }),
  generateModelingWorkflow: (
    id: number,
    body?: {
      workflowCode?: string;
      workflowName?: string;
      cronExpression?: string;
      includeDqcNode?: boolean;
      customSql?: string;
      dryRun?: boolean;
    }
  ) =>
    apiRequest<{
      designId: number;
      tableCode: string;
      workflowCode: string;
      workflowName: string;
      cronExpression: string;
      includeDqcNode: boolean;
      hasAssetId?: boolean;
      nodeCount?: number;
      sqlTemplate: string;
      dryRun?: boolean;
      workflow?: any;
    }>(`/api/v1/modeling/tables/${id}/generate-workflow`, {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
  pushModelingToSemantic: (
    id: number,
    body?: {
      modelCode?: string;
      modelName?: string;
      domainCode?: string;
      timeColumn?: string;
    }
  ) =>
    apiRequest<{
      designId: number;
      tableCode: string;
      modelCode: string;
      modelName: string;
      primaryTableId: number;
      timeColumn: string;
      joinCount: number;
      dimensionCount: number;
      model?: any;
    }>(`/api/v1/modeling/tables/${id}/push-semantic`, {
      method: 'POST',
      body: JSON.stringify(body || {}),
    }),
};
