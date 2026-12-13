import type {
  AlertEvaluationResult,
  AlertOperator,
  AlertSeverity,
  DashboardWidgetInstance,
  TabContainerItem,
  WidgetAlertRule,
  WidgetDataState,
} from './types';

const SEVERITY_PRIORITY: Record<AlertSeverity, number> = {
  critical: 0,
  warning: 1,
  success: 2,
};

export const ALERT_OPERATOR_LABELS: Record<AlertOperator, string> = {
  gt: '>',
  gte: '≥',
  lt: '<',
  lte: '≤',
  eq: '=',
  neq: '≠',
};

export const ALERT_SEVERITY_META: Record<
  AlertSeverity,
  { label: string; badge: string; color: string; tagColor: string }
> = {
  critical: { label: '严重预警', badge: '严重预警', color: '#f53f3f', tagColor: 'red' },
  warning: { label: '异常预警', badge: '异常预警', color: '#ff7d00', tagColor: 'orangered' },
  success: { label: '达标高亮', badge: '已达标', color: '#00b42a', tagColor: 'green' },
};

const AGG_LABELS: Record<string, string> = {
  sum: '汇总',
  avg: '均值',
  max: '最大值',
  min: '最小值',
  first: '首行',
  last: '末行',
};

function compareValue(actual: number, op: AlertOperator, threshold: number): boolean {
  switch (op) {
    case 'gt':
      return actual > threshold;
    case 'gte':
      return actual >= threshold;
    case 'lt':
      return actual < threshold;
    case 'lte':
      return actual <= threshold;
    case 'eq':
      return Math.abs(actual - threshold) < 1e-6;
    case 'neq':
      return Math.abs(actual - threshold) >= 1e-6;
    default:
      return false;
  }
}

function resolveMetricField(
  widget: DashboardWidgetInstance,
  dataState: WidgetDataState,
  rule: WidgetAlertRule
): string {
  if (rule.metricField?.trim()) return rule.metricField.trim();
  if (widget.props?.metricField) return String(widget.props.metricField);
  if (dataState.resolvedApp?.metrics?.length) return dataState.resolvedApp.metrics[0];
  const first = dataState.rows?.[0];
  if (first) {
    const numKey = Object.keys(first).find((k) => typeof first[k] === 'number');
    if (numKey) return numKey;
  }
  return '';
}

function computeAggValue(
  rows: any[],
  field: string,
  aggMode: string,
  staticFallback?: any
): number | null {
  const nums = (rows || [])
    .map((r) => Number(r[field]))
    .filter((n) => !Number.isNaN(n) && Number.isFinite(n));

  if (!nums.length) {
    if (staticFallback !== undefined && staticFallback !== '') {
      const n = Number(staticFallback);
      return Number.isFinite(n) ? n : null;
    }
    return null;
  }

  switch (aggMode) {
    case 'avg':
      return nums.reduce((a, b) => a + b, 0) / nums.length;
    case 'max':
      return Math.max(...nums);
    case 'min':
      return Math.min(...nums);
    case 'first':
      return nums[0];
    case 'last':
      return nums[nums.length - 1];
    default:
      return nums.reduce((a, b) => a + b, 0);
  }
}

function formatCompactNumber(val: number): string {
  if (!Number.isFinite(val)) return '-';
  const abs = Math.abs(val);
  if (abs >= 1e8) return `${(val / 1e8).toFixed(2)}亿`;
  if (abs >= 1e4) return `${(val / 1e4).toFixed(2)}万`;
  return Number.isInteger(val) ? val.toLocaleString('zh-CN') : val.toLocaleString('zh-CN', { maximumFractionDigits: 2 });
}

/**
 * 评估单个组件的条件预警规则，按严重程度优先级（critical > warning > success）返回首条命中结果。
 */
export function evaluateWidgetAlert(
  widget: DashboardWidgetInstance,
  dataState?: WidgetDataState,
  extra?: { containerId?: string; tabId?: string }
): AlertEvaluationResult | null {
  if (!dataState || dataState.loading || dataState.error) return null;
  const rules = Array.isArray(widget.props?.alertRules)
    ? (widget.props.alertRules as WidgetAlertRule[])
    : [];
  const enabledRules = rules.filter(
    (r) => r && r.enabled !== false && Number.isFinite(Number(r.threshold))
  );
  if (!enabledRules.length) return null;

  const sorted = [...enabledRules].sort(
    (a, b) => (SEVERITY_PRIORITY[a.severity] ?? 9) - (SEVERITY_PRIORITY[b.severity] ?? 9)
  );

  for (const rule of sorted) {
    const field = resolveMetricField(widget, dataState, rule);
    if (!field) continue;
    const aggMode = rule.aggMode || String(widget.props?.aggMode || 'sum');
    const actual = computeAggValue(dataState.rows, field, aggMode, widget.props?.staticValue);
    if (actual === null) continue;
    const threshold = Number(rule.threshold);
    if (compareValue(actual, rule.operator, threshold)) {
      const opText = ALERT_OPERATOR_LABELS[rule.operator] || rule.operator;
      const aggText = AGG_LABELS[aggMode] || '汇总';
      const baseExpr = `${field}(${aggText}) ${formatCompactNumber(actual)} ${opText} ${formatCompactNumber(threshold)}`;
      const summary = rule.label?.trim() ? `${rule.label.trim()}（${baseExpr}）` : baseExpr;
      return {
        widgetId: widget.id,
        widgetTitle: widget.title,
        containerId: extra?.containerId,
        tabId: extra?.tabId,
        rule,
        actualValue: actual,
        metricField: field,
        summary,
      };
    }
  }
  return null;
}

/**
 * 汇总整张看板（含 Tab 容器子组件）所有已触发的预警项，按严重程度排序。
 */
export function evaluateDashboardAlerts(
  widgets: DashboardWidgetInstance[],
  widgetDataMap: Record<string, WidgetDataState>
): AlertEvaluationResult[] {
  const list: AlertEvaluationResult[] = [];
  for (const w of widgets) {
    if (w.type === 'tab-container') {
      const tabs = Array.isArray(w.props?.tabs) ? (w.props.tabs as TabContainerItem[]) : [];
      for (const tab of tabs) {
        if (!tab.widget) continue;
        const hit = evaluateWidgetAlert(tab.widget, widgetDataMap[tab.widget.id], {
          containerId: w.id,
          tabId: tab.id,
        });
        if (hit) list.push(hit);
      }
    } else {
      const hit = evaluateWidgetAlert(w, widgetDataMap[w.id]);
      if (hit) list.push(hit);
    }
  }
  return list.sort(
    (a, b) => (SEVERITY_PRIORITY[a.rule.severity] ?? 9) - (SEVERITY_PRIORITY[b.rule.severity] ?? 9)
  );
}
