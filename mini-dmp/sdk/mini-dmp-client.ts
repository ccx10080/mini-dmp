/**
 * mini-bi 对接 mini-dmp 数据中台 TypeScript 客户端 SDK
 * 可直接复制到 mini-bi-web/src/api/mini-dmp-client.ts 中使用。
 */

export interface DmpDimensionMeta {
  dim_code: string;
  dim_name: string;
  data_type: string;
  is_time_dim: boolean;
  hierarchy_cfg?: string;
  granularities?: string;
  description?: string;
}

export interface DmpMetricMeta {
  metric_code: string;
  metric_name: string;
  metric_type: 'ATOMIC' | 'DERIVED' | 'COMPOSITE';
  unit: string;
  format_pattern: string;
  biz_caliber: string;
  biz_owner: string;
  tech_owner: string;
  current_version: number;
}

export interface DmpSemanticModelTree {
  model_code: string;
  model_name: string;
  domain_code: string;
  time_column: string;
  owner: string;
  last_sync_at?: string;
  dimensions: DmpDimensionMeta[];
  metrics: DmpMetricMeta[];
}

export interface DmpMetricQueryPayload {
  modelCode: string;
  metrics: string[];
  dimensions?: string[];
  startDate?: string;
  endDate?: string;
  timeGranularity?: 'day' | 'week' | 'month' | 'quarter' | 'year';
  compareType?: 'YOY' | 'MOM';
  filters?: Record<string, string>;
  limit?: number;
  useCache?: boolean;
}

export interface DmpUserContext {
  userId?: string;
  role?: string;
  region?: string;
}

export class MiniDmpClient {
  private readonly baseUrl: string;
  private readonly clientId: string;

  constructor(baseUrl = 'http://localhost:8090', clientId = 'mini-bi-web') {
    this.baseUrl = baseUrl.replace(/\/$/, '');
    this.clientId = clientId;
  }

  async fetchModelTree(): Promise<DmpSemanticModelTree[]> {
    const res = await this.request<{ items: DmpSemanticModelTree[] }>('/api/v1/catalog/datasets');
    return res.items;
  }

  async queryMetrics(payload: DmpMetricQueryPayload, user?: DmpUserContext) {
    const headers: Record<string, string> = { 'X-Client-Id': this.clientId };
    if (user?.userId) headers['X-User-Id'] = user.userId;
    if (user?.role) headers['X-User-Role'] = user.role;
    if (user?.region) headers['X-User-Region'] = user.region;

    return this.request<{
      rows: Record<string, any>[];
      meta: { rowCount: number; hitCache: boolean; hitPreAgg: string | null; durationMs: number; compiledSql: string };
    }>('/api/v1/metrics/query', {
      method: 'POST',
      headers,
      body: JSON.stringify(payload),
    });
  }

  async fetchMetricLineage(metricCode: string, depth = 3) {
    return this.request<{
      metricCode: string;
      metricName: string;
      primaryTable: string;
      upstreamGraph: { rootNode: string; nodes: string[]; edges: any[] };
      recentDqcLogs: any[];
    }>(`/api/v1/catalog/metrics/${encodeURIComponent(metricCode)}/lineage?depth=${depth}`);
  }

  private async request<T>(path: string, init: RequestInit = {}): Promise<T> {
    const resp = await fetch(`${this.baseUrl}${path}`, {
      ...init,
      headers: {
        'Content-Type': 'application/json',
        ...(init.headers as Record<string, string> | undefined),
      },
    });
    const json = await resp.json();
    if (!resp.ok || json.code !== 'OK') {
      throw new Error(json.message || `mini-dmp request failed (${resp.status})`);
    }
    return json.data as T;
  }
}
