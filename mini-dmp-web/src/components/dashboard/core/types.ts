import type { Component } from 'vue';
import {
  buildNestedColHeaderRows,
  sortColTuples,
  type MetricFormatConfig,
  type PivotChildRow,
  type PivotDataModel,
  type PivotGroupRow,
  type PivotTabularRow,
} from '../../olap/olapTypes';
import type { SavedDataApp } from '../../../utils/dataAppsStore';

export type WidgetCategory = 'kpi' | 'chart' | 'table' | 'content' | 'embed' | 'container' | 'filter';

export type DashboardTheme = 'business' | 'dark-screen' | 'minimal';

export interface TabContainerItem {
  id: string;
  title: string;
  widget: DashboardWidgetInstance | null;
}

export interface WidgetPosition {
  x: number; // 0..11
  y: number; // 0..N
  w: number; // 1..12
  h: number; // rows (>= 1)
}

export interface WidgetDataSource {
  kind: 'SAVED_APP' | 'SEMANTIC_QUERY' | 'REPORT_DEF' | 'STATIC';
  refId?: string;
  shortCode?: string;
  queryPayload?: Record<string, any>;
}

export interface ReportSummaryItem {
  reportId: string;
  shortCode?: string;
  name: string;
  orgName?: string;
  status?: 'PUBLISHED' | 'DRAFT' | string;
  publishedVersion?: number;
  draftVersion?: number;
}

export interface WidgetLinkageConfig {
  listenGlobalFilters?: boolean; // 默认 true
  listenCrossFilter?: boolean;   // 默认 true
  ignoreDims?: string[];
}

export interface GlobalFilterDef {
  dim: string;
  label: string;
  modelCode?: string;
  controlType?: 'multi-select' | 'single-select';
}

export interface GlobalFilterState {
  datePreset: string;            // '' | 'LAST_7D' | 'LAST_30D' | 'MTD' | 'QTD' | 'YTD'
  startDate: string;
  endDate: string;
  dims: Record<string, string[]>;
}

export interface CrossFilterState {
  sourceWidgetId: string;
  sourceTitle: string;
  dim: string;
  dimLabel?: string;
  value: string;
}

export interface DashboardRuntimeFilterContext {
  globalFilters: GlobalFilterState;
  crossFilters: CrossFilterState[];
  viewerRole?: string;
}

export interface DashboardAccessPolicy {
  allowedRoles?: string[];
  allowPublicLink?: boolean;
}

export interface DashboardSubscriptionItem {
  subId: string;
  subName: string;
  dashboardId: string;
  cronExpression: string;
  channelCode: string;
  viewerRole: string;
  notifyMode: 'ALWAYS' | 'ALERT_ONLY';
  enabled: boolean;
  lastRunAt?: string;
  lastStatus?: string;
  updatedAt?: string;
}

export interface DashboardPushLogItem {
  id: number;
  subId: string;
  dashboardId: string;
  channelCode: string;
  status: string;
  message: string;
  triggeredBy: string;
  sentAt: string;
}

export interface DashboardDrillthroughRequest {
  title: string;
  modelCode: string;
  startDate?: string;
  endDate?: string;
  dateRangePreset?: string;
  extraPredicates?: Array<{ dim: string; label?: string; value: string }>;
}

export type AlertOperator = 'gt' | 'gte' | 'lt' | 'lte' | 'eq' | 'neq';
export type AlertSeverity = 'critical' | 'warning' | 'success';

export interface WidgetAlertRule {
  id: string;
  enabled?: boolean;
  metricField?: string;
  aggMode?: 'sum' | 'avg' | 'max' | 'min' | 'first' | 'last';
  operator: AlertOperator;
  threshold: number;
  severity: AlertSeverity;
  label?: string;
}

export interface AlertEvaluationResult {
  widgetId: string;
  widgetTitle: string;
  containerId?: string;
  tabId?: string;
  rule: WidgetAlertRule;
  actualValue: number;
  metricField: string;
  summary: string;
}

export interface WidgetMobileConfig {
  hidden?: boolean;
  order?: number;
}

export interface DashboardWidgetInstance {
  id: string;
  type: string;
  title: string;
  pos: WidgetPosition;
  dataSource?: WidgetDataSource;
  props: Record<string, any>;
  linkage?: WidgetLinkageConfig;
  mobile?: WidgetMobileConfig;
}

export interface DashboardLayoutConfig {
  cols: number;
  rowHeight: number;
  gap: number;
}

export interface DashboardSchema {
  id: string;
  shortCode?: string;
  name: string;
  description?: string;
  folder?: string;
  status: 'DRAFT' | 'PUBLISHED';
  versionNo?: number;
  builtin?: boolean;
  updatedAt?: string;
  theme?: DashboardTheme;
  refreshIntervalSec?: number;
  accessPolicy?: DashboardAccessPolicy;
  globalFilters?: GlobalFilterDef[];
  layout: DashboardLayoutConfig;
  widgets: DashboardWidgetInstance[];
}

export interface WidgetDataState {
  loading: boolean;
  rows: any[];
  meta?: {
    durationMs?: number;
    rowCount?: number;
    hitPreAgg?: boolean;
    [k: string]: any;
  } | null;
  resolvedApp?: SavedDataApp | null;
  reportPage?: any | null;
  reportParams?: Record<string, any>;
  error?: string;
}

export interface DashboardWidgetPlugin<TProps = Record<string, any>> {
  type: string;
  name: string;
  description: string;
  category: WidgetCategory;
  badge?: string;
  defaultSize: { w: number; h: number; minW?: number; minH?: number };
  defaultProps: () => TProps;
  defaultDataSource?: () => WidgetDataSource;
  capabilities: {
    supportsDataSource: boolean;
    supportsRefresh: boolean;
    supportsOpenAdhoc?: boolean;
    supportsOpenApi?: boolean;
  };
  renderer: Component;
}

/**
 * 将平面行数据构造为 OlapPivotTable 可直接消费的 PivotDataModel，
 * 供即席嵌入插件（adhoc-embed）复用完整透视能力。
 */
export function buildPivotDataModelFromRows(opts: {
  rows: any[];
  rowDims: string[];
  colDims: string[];
  metrics: string[];
  dimNameMap?: Record<string, string>;
  metricNameMap?: Record<string, string>;
}): PivotDataModel | null {
  const { rows, metrics } = opts;
  if (!rows.length || !metrics.length) return null;

  let rowDims = [...(opts.rowDims || [])];
  let colDims = [...(opts.colDims || [])];
  if (!rowDims.length && colDims.length >= 2) {
    rowDims = [colDims[0]];
    colDims = colDims.slice(1);
  }
  if (!colDims.length && rowDims.length >= 2) {
    colDims = [rowDims[rowDims.length - 1]];
    rowDims = rowDims.slice(0, -1);
  }
  if (!rowDims.length || !colDims.length) return null;

  const dimNameMap = opts.dimNameMap || {};
  const rowLabel = rowDims.map((d) => dimNameMap[d] || d).join(' / ');
  const colLabel = colDims.map((d) => dimNameMap[d] || d).join(' / ');
  const rowDimNames = rowDims.map((d) => dimNameMap[d] || d);

  const colTupleMap = new Map<string, string[]>();
  const rowTupleMap = new Map<string, string[]>();
  const cellMap = new Map<string, Record<string, Record<string, number>>>();

  for (const r of rows) {
    const rTuple = rowDims.map((d) => String(r[d] ?? '空'));
    const cTuple = colDims.map((d) => String(r[d] ?? '空'));
    const rk = rTuple.join(' / ');
    const ck = cTuple.join(' / ');
    rowTupleMap.set(rk, rTuple);
    colTupleMap.set(ck, cTuple);
    if (!cellMap.has(rk)) cellMap.set(rk, {});
    const rowBucket = cellMap.get(rk)!;
    if (!rowBucket[ck]) rowBucket[ck] = {};
    for (const m of metrics) {
      rowBucket[ck][m] = (rowBucket[ck][m] || 0) + Number(r[m] || 0);
    }
  }

  const sortedColTuples = sortColTuples(Array.from(colTupleMap.values()));
  const totalColCount = sortedColTuples.length;
  const truncatedCols = totalColCount > 120;
  const visibleColTuples = truncatedCols ? sortedColTuples.slice(0, 120) : sortedColTuples;
  const colKeys = visibleColTuples.map((t) => t.join(' / '));
  const colHeaderRows = buildNestedColHeaderRows(visibleColTuples, metrics.length);
  const headerRowCount = colHeaderRows.length + (metrics.length > 1 ? 1 : 0);

  const colTotals: Record<string, Record<string, number>> = {};
  const grandTotals: Record<string, number> = {};
  const maxByMetric: Record<string, number> = {};
  const minByMetric: Record<string, number> = {};
  for (const m of metrics) {
    grandTotals[m] = 0;
    maxByMetric[m] = 0;
    minByMetric[m] = Infinity;
  }

  const groupMap = new Map<string, PivotGroupRow>();
  const sortedRowKeys = Array.from(rowTupleMap.keys()).sort((a, b) => a.localeCompare(b, 'zh-CN'));
  const hasMultiRowDims = rowDims.length > 1;

  for (const rk of sortedRowKeys) {
    const tuple = rowTupleMap.get(rk)!;
    const cells = cellMap.get(rk) || {};
    const rowTotals: Record<string, number> = {};
    for (const m of metrics) rowTotals[m] = 0;

    for (const ck of colKeys) {
      if (!colTotals[ck]) colTotals[ck] = {};
      for (const m of metrics) {
        const v = cells[ck]?.[m];
        if (v !== undefined) {
          rowTotals[m] += v;
          colTotals[ck][m] = (colTotals[ck][m] || 0) + v;
          grandTotals[m] += v;
          if (v > maxByMetric[m]) maxByMetric[m] = v;
          if (v < minByMetric[m]) minByMetric[m] = v;
        }
      }
    }

    const child: PivotChildRow = {
      rk,
      subLabel: hasMultiRowDims ? tuple.slice(1).join(' / ') : rk,
      tuple,
      cells,
      rowTotals,
    };

    const gKey = hasMultiRowDims ? tuple[0] : '__all__';
    if (!groupMap.has(gKey)) {
      groupMap.set(gKey, { key: gKey, totals: {}, rowTotals: {}, children: [] });
    }
    const grp = groupMap.get(gKey)!;
    grp.children.push(child);
    for (const m of metrics) {
      grp.rowTotals[m] = (grp.rowTotals[m] || 0) + rowTotals[m];
    }
    for (const ck of colKeys) {
      if (!grp.totals[ck]) grp.totals[ck] = {};
      for (const m of metrics) {
        const v = cells[ck]?.[m];
        if (v !== undefined) {
          grp.totals[ck][m] = (grp.totals[ck][m] || 0) + v;
        }
      }
    }
  }

  for (const m of metrics) {
    if (!Number.isFinite(minByMetric[m])) minByMetric[m] = 0;
  }

  const groups = Array.from(groupMap.values());
  const tabularRows: PivotTabularRow[] = [];
  for (const grp of groups) {
    grp.children.forEach((child, idx) => {
      tabularRows.push({
        rk: child.rk,
        tuple: child.tuple,
        firstColSpan: idx === 0 ? grp.children.length : 0,
        cells: child.cells,
        rowTotals: child.rowTotals,
      });
    });
  }

  return {
    rowLabel,
    colLabel,
    rowDimCodes: rowDims,
    colDimCodes: colDims,
    rowDimNames,
    metrics,
    hasMultiRowDims,
    colKeys,
    colHeaderRows,
    headerRowCount,
    truncatedCols,
    totalColCount,
    groups,
    tabularRows,
    colTotals,
    grandTotals,
    maxByMetric,
    minByMetric,
  };
}

export type MetricFormatsMap = Record<string, MetricFormatConfig>;
