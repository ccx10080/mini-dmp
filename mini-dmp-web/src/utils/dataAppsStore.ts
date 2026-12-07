export interface AdhocFilterItem {
  dim: string;
  value: string;
}

export interface AdhocHavingItem {
  metric: string;
  op: string;
  value: number | string;
}

export interface SavedDataApp {
  id: string;
  name: string;
  description: string;
  chartType: 'pivot' | 'bar' | 'line' | 'donut' | 'combo' | 'table';
  modelCode: string;
  rowDims: string[];
  colDims: string[];
  metrics: string[];
  filters: AdhocFilterItem[];
  having?: AdhocHavingItem[];
  startDate: string;
  endDate: string;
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

export function buildMetricQueryPayload(app: {
  modelCode: string;
  rowDims: string[];
  colDims: string[];
  metrics: string[];
  filters: AdhocFilterItem[];
  having?: AdhocHavingItem[];
  startDate?: string;
  endDate?: string;
  timeGranularity?: string;
  compareType?: string;
  orderBy?: string;
  orderDir?: string;
  limit?: number;
  useCache?: boolean;
}) {
  const dims = Array.from(new Set([...(app.rowDims || []), ...(app.colDims || [])]));
  const filterMap: Record<string, string> = {};
  for (const f of app.filters || []) {
    if (f.dim && f.value.trim()) {
      filterMap[f.dim] = f.value.trim();
    }
  }
  const cleanHaving = (app.having || [])
    .filter((h) => h.metric && h.op && h.value !== '' && h.value !== null && h.value !== undefined)
    .map((h) => ({ metric: h.metric, op: h.op, value: Number(h.value) }))
    .filter((h) => !Number.isNaN(h.value));
  return {
    modelCode: app.modelCode,
    metrics: app.metrics,
    dimensions: dims,
    startDate: app.startDate || undefined,
    endDate: app.endDate || undefined,
    timeGranularity: app.timeGranularity || undefined,
    compareType: app.compareType || undefined,
    orderBy: app.orderBy || undefined,
    orderDir: app.orderDir || undefined,
    filters: Object.keys(filterMap).length ? filterMap : undefined,
    having: cleanHaving.length ? cleanHaving : undefined,
    limit: app.limit || 500,
    useCache: app.useCache !== false,
  };
}
