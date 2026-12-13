export type FilterOperator =
  | 'IN'
  | 'NOT_IN'
  | 'EQ'
  | 'NE'
  | 'LIKE'
  | 'NOT_LIKE'
  | 'BETWEEN'
  | 'GT'
  | 'GTE'
  | 'LT'
  | 'LTE'
  | 'IS_NULL'
  | 'IS_NOT_NULL';

export interface AdhocFilterItem {
  dim: string;
  op?: FilterOperator;
  value: string;
  values?: string[];
}

export interface FilterNode {
  logic?: 'AND' | 'OR';
  children?: FilterNode[];
  dim?: string;
  op?: FilterOperator;
  values?: string[];
}

export interface SortSpec {
  field: string;
  dir: 'ASC' | 'DESC';
}

export interface TableCalcSpec {
  type: 'RANK' | 'DENSE_RANK' | 'RUNNING_SUM' | 'PCT_OF_TOTAL';
  metric: string;
  partitionBy?: string[];
  orderBy?: string;
  orderDir?: 'ASC' | 'DESC';
  alias?: string;
}

export interface AdhocHavingItem {
  metric: string;
  op: string;
  value: number | string;
}

export interface AdHocMetricSpec {
  code: string;
  label: string;
  aggType?: 'SUM' | 'AVG' | 'COUNT' | 'COUNT_DISTINCT' | 'MAX' | 'MIN';
  field?: string;
  expr?: string;
}

import type { MetricFormatConfig, PublishOptions } from '../components/olap/olapTypes';

export interface SavedDataApp {
  id: string;
  shortCode?: string;
  name: string;
  description: string;
  chartType: 'pivot' | 'bar' | 'line' | 'donut' | 'combo' | 'table';
  modelCode: string;
  rowDims: string[];
  colDims: string[];
  metrics: string[];
  adHocMetrics?: AdHocMetricSpec[];
  metricFormats?: Record<string, MetricFormatConfig>;
  publishMode?: 'DRAFT' | 'PUBLISHED';
  publishOptions?: PublishOptions;
  filters: AdhocFilterItem[];
  filterLogic?: 'AND' | 'OR';
  having?: AdhocHavingItem[];
  startDate: string;
  endDate: string;
  dateRangePreset?: string;
  timeGranularity?: string;
  compareType?: string;
  orderBy?: string;
  orderDir?: string;
  limit: number;
  builtin?: boolean;
  updatedAt: string;
}

const STORAGE_KEY = 'mini-dmp-data-apps-v1';

const DEFAULT_DATA_APPS: SavedDataApp[] = [
  {
    id: 'app_region_channel_pivot',
    name: '大区 × 渠道交叉透视分析',
    description: '按销售大区与下单渠道进行二维交叉汇总，快速定位核心渠道贡献',
    chartType: 'pivot',
    modelCode: 'sm_trade_order',
    rowDims: ['region_name'],
    colDims: ['channel'],
    metrics: ['pay_amount', 'paid_order_cnt'],
    filters: [],
    startDate: '2026-11-01',
    endDate: '2026-11-30',
    timeGranularity: '',
    compareType: '',
    orderBy: 'pay_amount',
    orderDir: 'DESC',
    limit: 500,
    builtin: true,
    updatedAt: '2026-12-06',
  },
  {
    id: 'app_daily_gmv_trend',
    name: '交易金额日趋势监控',
    description: '按支付日期观察成交金额与订单量走势，自动命中 DWS 预聚合加速',
    chartType: 'line',
    modelCode: 'sm_trade_order',
    rowDims: ['pay_date'],
    colDims: [],
    metrics: ['pay_amount', 'paid_order_cnt'],
    filters: [],
    startDate: '2026-11-01',
    endDate: '2026-11-30',
    timeGranularity: 'day',
    compareType: '',
    orderBy: 'pay_date',
    orderDir: 'ASC',
    limit: 500,
    builtin: true,
    updatedAt: '2026-12-06',
  },
  {
    id: 'app_region_aov_compare',
    name: '各大区成交额与客单价对比',
    description: '横向对比各大区支付金额与综合客单价（AOV）表现',
    chartType: 'bar',
    modelCode: 'sm_trade_order',
    rowDims: ['region_name'],
    colDims: [],
    metrics: ['pay_amount', 'aov'],
    filters: [],
    startDate: '2026-11-01',
    endDate: '2026-11-30',
    timeGranularity: '',
    compareType: '',
    orderBy: 'pay_amount',
    orderDir: 'DESC',
    limit: 500,
    builtin: true,
    updatedAt: '2026-12-06',
  },
];

export function loadDataApps(): SavedDataApp[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(DEFAULT_DATA_APPS));
      return [...DEFAULT_DATA_APPS];
    }
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed) && parsed.length > 0) {
      return parsed;
    }
  } catch {
    // ignore storage errors
  }
  return [...DEFAULT_DATA_APPS];
}

export function saveDataApp(app: SavedDataApp): SavedDataApp[] {
  const list = loadDataApps();
  const idx = list.findIndex((item) => item.id === app.id);
  if (idx >= 0) {
    list[idx] = app;
  } else {
    list.unshift(app);
  }
  localStorage.setItem(STORAGE_KEY, JSON.stringify(list));
  return list;
}

export function deleteDataApp(id: string): SavedDataApp[] {
  const list = loadDataApps().filter((item) => item.id !== id);
  localStorage.setItem(STORAGE_KEY, JSON.stringify(list));
  return list;
}

export async function loadDataAppsRemote(api: { listDataApps: () => Promise<{ items: any[] }> }): Promise<SavedDataApp[]> {
  try {
    const res = await api.listDataApps();
    const remote: SavedDataApp[] = res.items || [];
    const map = new Map<string, SavedDataApp>();
    for (const a of DEFAULT_DATA_APPS) map.set(a.id, a);
    for (const a of remote) map.set(a.id, a);
    const merged = Array.from(map.values());
    localStorage.setItem(STORAGE_KEY, JSON.stringify(merged));
    return merged;
  } catch {
    return loadDataApps();
  }
}

export async function saveDataAppRemote(
  api: { saveDataApp: (body: any) => Promise<any> },
  app: SavedDataApp
): Promise<SavedDataApp[]> {
  try {
    const saved = await api.saveDataApp(app);
    return saveDataApp({ ...app, shortCode: saved?.shortCode || app.shortCode });
  } catch {
    return saveDataApp(app);
  }
}

export async function deleteDataAppRemote(
  api: { deleteDataApp: (id: string) => Promise<any> },
  id: string
): Promise<SavedDataApp[]> {
  try {
    await api.deleteDataApp(id);
  } catch {
    // ignore offline errors
  }
  return deleteDataApp(id);
}

export function buildFilterTree(filters: AdhocFilterItem[], logic: 'AND' | 'OR' = 'AND'): FilterNode | undefined {
  const children: FilterNode[] = [];
  for (const f of filters || []) {
    if (!f.dim) continue;
    const op: FilterOperator = f.op || 'IN';
    if (op === 'IS_NULL' || op === 'IS_NOT_NULL') {
      children.push({ dim: f.dim, op });
      continue;
    }
    const rawValues =
      f.values && f.values.length
        ? f.values.map((v) => String(v ?? '').trim()).filter(Boolean)
        : (f.value || '')
            .split(',')
            .map((s) => s.trim())
            .filter(Boolean);
    if (op === 'BETWEEN') {
      if (rawValues.length >= 2) {
        children.push({ dim: f.dim, op, values: [rawValues[0], rawValues[1]] });
      }
      continue;
    }
    if (!rawValues.length) continue;
    children.push({ dim: f.dim, op, values: rawValues });
  }
  if (!children.length) return undefined;
  if (children.length === 1) return children[0];
  return { logic, children };
}

export function buildMetricQueryPayload(app: {
  modelCode: string;
  rowDims: string[];
  colDims: string[];
  metrics: string[];
  adHocMetrics?: AdHocMetricSpec[];
  filters: AdhocFilterItem[];
  filterLogic?: 'AND' | 'OR';
  having?: AdhocHavingItem[];
  startDate?: string;
  endDate?: string;
  dateRangePreset?: string;
  timeGranularity?: string;
  compareType?: string;
  orderBy?: string;
  orderDir?: string;
  sorts?: SortSpec[];
  pivotTotalMode?: 'NONE' | 'ROW' | 'COL' | 'BOTH';
  tableCalcs?: TableCalcSpec[];
  limit?: number;
  useCache?: boolean;
}) {
  const dims = Array.from(new Set([...(app.rowDims || []), ...(app.colDims || [])]));
  const filterTree = buildFilterTree(app.filters || [], app.filterLogic || 'AND');
  const cleanHaving = (app.having || [])
    .filter((h) => h.metric && h.op && h.value !== '' && h.value !== null && h.value !== undefined)
    .map((h) => ({ metric: h.metric, op: h.op, value: Number(h.value) }))
    .filter((h) => !Number.isNaN(h.value));
  const usePreset = Boolean(app.dateRangePreset && !app.startDate && !app.endDate);

  return {
    modelCode: app.modelCode,
    metrics: app.metrics,
    adHocMetrics: app.adHocMetrics?.length ? app.adHocMetrics : undefined,
    dimensions: dims,
    rowDims: app.rowDims?.length ? app.rowDims : undefined,
    colDims: app.colDims?.length ? app.colDims : undefined,
    pivotTotalMode: app.pivotTotalMode && app.pivotTotalMode !== 'NONE' ? app.pivotTotalMode : undefined,
    startDate: usePreset ? undefined : app.startDate || undefined,
    endDate: usePreset ? undefined : app.endDate || undefined,
    dateRangePreset: usePreset ? app.dateRangePreset : undefined,
    timeGranularity: app.timeGranularity || undefined,
    compareType: app.compareType || undefined,
    orderBy: app.sorts?.length ? undefined : app.orderBy || undefined,
    orderDir: app.sorts?.length ? undefined : app.orderDir || undefined,
    sorts: app.sorts?.length ? app.sorts : undefined,
    tableCalcs: app.tableCalcs?.length ? app.tableCalcs : undefined,
    filterTree,
    having: cleanHaving.length ? cleanHaving : undefined,
    limit: app.limit || 500,
    useCache: app.useCache !== false,
  };
}
