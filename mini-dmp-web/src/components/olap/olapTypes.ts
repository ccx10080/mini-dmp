import type { FilterOperator } from '../../utils/dataAppsStore';

export interface UiFilterItem {
  dim: string;
  op: FilterOperator;
  value: string;
  valEnd?: string;
  values: string[] | string;
}

export interface UiHavingItem {
  metric: string;
  op: string;
  value: number | undefined;
}

export interface SqlHistoryItem {
  time: string;
  dsCode: string;
  sql: string;
  rowCount: number;
  durationMs: number;
}

export interface DrillStep {
  dim: string;
  val: string;
  prevRowDims: string[];
}

export interface ColHeaderCell {
  label: string;
  span: number;
}

export type PivotNumberFormat = 'auto' | 'currency' | 'percent' | 'compact' | 'decimal2';
export type PivotCondFormat = 'none' | 'heatmap' | 'databar' | 'traffic';
export type MetricScale = 1 | 1000 | 10000 | 1000000 | 100000000;

export interface MetricFormatConfig {
  type: 'auto' | 'number' | 'currency' | 'percent';
  scale: MetricScale;
  decimals: number;
  useGrouping: boolean;
  prefix?: string;
  suffix?: string;
  condFormat?: PivotCondFormat;
  showPct?: boolean;
}

export interface PublishOptions {
  exposedFilters: string[];
  allowExport: boolean;
  allowDrillthrough: boolean;
}

export const SCALE_UNIT_LABELS: Record<MetricScale, string> = {
  1: '',
  1000: '千',
  10000: '万',
  1000000: '百万',
  100000000: '亿',
};

export const DEFAULT_METRIC_FORMAT: MetricFormatConfig = {
  type: 'auto',
  scale: 1,
  decimals: 2,
  useGrouping: true,
  prefix: '',
  suffix: '',
  condFormat: 'none',
  showPct: false,
};

export function inferDefaultMetricFormat(metricMeta?: {
  unit?: string;
  format_pattern?: string;
  metric_code?: string;
  metric_name?: string;
}): MetricFormatConfig {
  const unit = String(metricMeta?.unit || '').trim();
  const pattern = String(metricMeta?.format_pattern || '').trim();
  const name = String(metricMeta?.metric_name || metricMeta?.metric_code || '');

  if (unit.includes('%') || pattern.includes('%') || name.includes('率') || name.includes('占比')) {
    return {
      type: 'percent',
      scale: 1,
      decimals: 2,
      useGrouping: true,
      prefix: '',
      suffix: '',
      condFormat: 'none',
      showPct: false,
    };
  }
  if (unit.includes('元') || unit.includes('¥') || pattern.includes('¥') || name.includes('金额') || name.includes('GMV') || name.includes('客单价')) {
    return {
      type: 'currency',
      scale: 1,
      decimals: 2,
      useGrouping: true,
      prefix: '¥',
      suffix: '',
      condFormat: 'heatmap',
      showPct: false,
    };
  }
  if (unit.includes('笔') || unit.includes('单') || unit.includes('人') || unit.includes('个') || unit.includes('件') || name.includes('数') || name.includes('量')) {
    return {
      type: 'number',
      scale: 1,
      decimals: 0,
      useGrouping: true,
      prefix: '',
      suffix: '',
      condFormat: 'none',
      showPct: false,
    };
  }
  return { ...DEFAULT_METRIC_FORMAT };
}

export function formatMetricHeaderLabel(
  baseName: string,
  cfg?: Partial<MetricFormatConfig>,
  rawUnit?: string
): string {
  const scale = (cfg?.scale || 1) as MetricScale;
  const scaleLabel = SCALE_UNIT_LABELS[scale] || '';
  const cleanUnit = (rawUnit || '').replace(/^¥/, '').trim();
  if (scaleLabel) {
    const combinedUnit = cleanUnit && !cleanUnit.startsWith(scaleLabel) ? `${scaleLabel}${cleanUnit}` : scaleLabel;
    return `${baseName} (${combinedUnit})`;
  }
  return baseName;
}

export type OlapChartKind =
  | 'bar'
  | 'bar_stack'
  | 'hbar'
  | 'line'
  | 'area'
  | 'donut'
  | 'combo'
  | 'scatter'
  | 'funnel'
  | 'heatmap';

export interface PivotChildRow {
  rk: string;
  subLabel: string;
  tuple: string[];
  cells: Record<string, Record<string, number>>;
  rowTotals: Record<string, number>;
}

export interface PivotGroupRow {
  key: string;
  totals: Record<string, Record<string, number>>;
  rowTotals: Record<string, number>;
  children: PivotChildRow[];
}

export interface PivotTabularRow {
  rk: string;
  tuple: string[];
  firstColSpan: number;
  cells: Record<string, Record<string, number>>;
  rowTotals: Record<string, number>;
}

export interface PivotDataModel {
  rowLabel: string;
  colLabel: string;
  rowDimCodes: string[];
  colDimCodes: string[];
  rowDimNames: string[];
  metrics: string[];
  hasMultiRowDims: boolean;
  colKeys: string[];
  colHeaderRows: ColHeaderCell[][];
  headerRowCount: number;
  truncatedCols: boolean;
  totalColCount: number;
  groups: PivotGroupRow[];
  tabularRows: PivotTabularRow[];
  colTotals: Record<string, Record<string, number>>;
  grandTotals: Record<string, number>;
  maxByMetric: Record<string, number>;
  minByMetric: Record<string, number>;
}

export const SERIES_COLORS = [
  '#165dff',
  '#0fc6c2',
  '#722ed1',
  '#ff7d00',
  '#00b42a',
  '#f53f3f',
  '#f7ba1e',
  '#3491fa',
];

export const DATE_PRESET_LABELS: Record<string, string> = {
  LAST_7D: '动态：近 7 天',
  LAST_30D: '动态：近 30 天',
  WTD: '动态：本周至今',
  MTD: '动态：本月至今',
  QTD: '动态：本季至今',
  YTD: '动态：本年至今',
  LAST_MONTH: '动态：上个自然月',
};

export function formatMetricValue(
  v: any,
  fmtOrCfg: PivotNumberFormat | Partial<MetricFormatConfig> = 'auto'
): string {
  if (v === undefined || v === null || v === '' || Number.isNaN(Number(v))) return '-';
  const num = Number(v);

  if (typeof fmtOrCfg === 'object' && fmtOrCfg !== null) {
    const type = fmtOrCfg.type || 'auto';
    const scale = fmtOrCfg.scale || 1;
    const useGrouping = fmtOrCfg.useGrouping !== false;
    const prefix = fmtOrCfg.prefix ?? (type === 'currency' ? '¥' : '');
    const suffix = fmtOrCfg.suffix ?? '';

    if (type === 'percent') {
      const decimals = fmtOrCfg.decimals ?? 2;
      const pct = Math.abs(num) <= 1 ? num * 100 : num;
      const formatted = pct.toLocaleString(undefined, {
        useGrouping,
        minimumFractionDigits: decimals,
        maximumFractionDigits: decimals,
      });
      return `${prefix}${formatted}%${suffix}`;
    }

    const scaled = scale > 1 ? num / scale : num;
    const decimals = fmtOrCfg.decimals ?? (type === 'auto' ? (Number.isInteger(scaled) ? 0 : 2) : 2);
    const minFrac = type === 'auto' && scale === 1 && Number.isInteger(scaled) ? 0 : decimals;
    const formatted = scaled.toLocaleString(undefined, {
      useGrouping,
      minimumFractionDigits: minFrac,
      maximumFractionDigits: decimals,
    });
    return `${prefix}${formatted}${suffix}`;
  }

  switch (fmtOrCfg) {
    case 'currency':
      return `¥${num.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
    case 'percent': {
      const pct = Math.abs(num) <= 1 ? num * 100 : num;
      return `${pct.toFixed(2)}%`;
    }
    case 'compact': {
      const abs = Math.abs(num);
      if (abs >= 1e8) return `${(num / 1e8).toFixed(2)}亿`;
      if (abs >= 1e4) return `${(num / 1e4).toFixed(2)}万`;
      return Number.isInteger(num)
        ? num.toLocaleString()
        : num.toLocaleString(undefined, { maximumFractionDigits: 2 });
    }
    case 'decimal2':
      return num.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 });
    default:
      return Number.isInteger(num)
        ? num.toLocaleString()
        : num.toLocaleString(undefined, { maximumFractionDigits: 2 });
  }
}

export function buildNestedColHeaderRows(colTuples: string[][], metricCount: number): ColHeaderCell[][] {
  if (!colTuples.length) return [];
  const depth = colTuples[0].length;
  const rows: ColHeaderCell[][] = [];
  for (let lvl = 0; lvl < depth; lvl++) {
    const row: ColHeaderCell[] = [];
    let i = 0;
    while (i < colTuples.length) {
      const prefix = colTuples[i].slice(0, lvl + 1).join('\u0001');
      let j = i + 1;
      while (j < colTuples.length && colTuples[j].slice(0, lvl + 1).join('\u0001') === prefix) {
        j++;
      }
      row.push({ label: colTuples[i][lvl], span: (j - i) * metricCount });
      i = j;
    }
    rows.push(row);
  }
  return rows;
}

export function sortColTuples(tuples: string[][]): string[][] {
  return [...tuples].sort((a, b) => {
    for (let i = 0; i < Math.min(a.length, b.length); i++) {
      const cmp = a[i].localeCompare(b[i], 'zh-CN');
      if (cmp !== 0) return cmp;
    }
    return a.length - b.length;
  });
}

export function parseHierarchyList(raw: any): string[] {
  if (Array.isArray(raw)) return raw.map((x) => String(x)).filter(Boolean);
  if (typeof raw === 'string' && raw.trim()) {
    try {
      const parsed = JSON.parse(raw);
      if (Array.isArray(parsed)) return parsed.map((x) => String(x)).filter(Boolean);
    } catch {
      return raw.split(',').map((s) => s.trim()).filter(Boolean);
    }
  }
  return [];
}
