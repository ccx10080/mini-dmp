<template>
  <div class="kpi-widget">
    <div class="kpi-accent-bar" :style="{ background: effectiveAccentColor }" />
    <div class="kpi-main">
      <div class="kpi-value-row">
        <span class="kpi-value" :style="{ color: effectiveAccentColor }">{{ formattedValue }}</span>
        <span v-if="scaleLabel" class="kpi-unit-badge">{{ scaleLabel }}</span>
      </div>
      <div
        v-if="activeAlert"
        class="kpi-alert-pill"
        :class="`is-${activeAlert.rule.severity}`"
        :title="activeAlert.summary"
      >
        {{ activeAlert.summary }}
      </div>
      <div v-else-if="subtitle" class="kpi-subtitle">{{ subtitle }}</div>
      <div class="kpi-meta-line">
        <span v-if="rowCount > 0">样本 {{ rowCount }} 条 · {{ aggModeLabel }}</span>
        <span v-else>静态 / 暂无行</span>
        <span v-if="deltaText" class="kpi-delta" :class="deltaClass">{{ deltaText }}</span>
      </div>
    </div>

    <div v-if="showSparkline && sparkPoints.length > 1" class="kpi-spark">
      <svg viewBox="0 0 120 42" preserveAspectRatio="none" class="kpi-spark-svg">
        <path :d="sparkAreaPath" :fill="effectiveAccentColor" fill-opacity="0.14" />
        <path :d="sparkLinePath" fill="none" :stroke="effectiveAccentColor" stroke-width="2" stroke-linecap="round" />
      </svg>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import { formatMetricValue, SCALE_UNIT_LABELS, type MetricScale } from '../../olap/olapTypes';
import { ALERT_SEVERITY_META, evaluateWidgetAlert } from '../core/useWidgetAlerts';
import type { DashboardWidgetInstance, WidgetDataState } from '../core/types';

const props = defineProps<{
  widget: DashboardWidgetInstance;
  dataState: WidgetDataState;
}>();

const activeAlert = computed(() => evaluateWidgetAlert(props.widget, props.dataState));
const accentColor = computed(() => String(props.widget.props?.accentColor || '#165dff'));
const effectiveAccentColor = computed(() =>
  activeAlert.value ? ALERT_SEVERITY_META[activeAlert.value.rule.severity].color : accentColor.value
);
const subtitle = computed(() => String(props.widget.props?.subtitle || ''));
const showSparkline = computed(() => Boolean(props.widget.props?.showSparkline));
const aggMode = computed(() => String(props.widget.props?.aggMode || 'sum'));

const aggModeLabel = computed(() => {
  const map: Record<string, string> = {
    sum: '汇总',
    avg: '均值',
    max: '最大值',
    min: '最小值',
    first: '首行',
    last: '末行',
  };
  return map[aggMode.value] || '汇总';
});

const metricField = computed(() => {
  const explicit = props.widget.props?.metricField;
  if (explicit) return String(explicit);
  const appMetrics = props.dataState.resolvedApp?.metrics;
  if (appMetrics?.length) return appMetrics[0];
  const firstRow = props.dataState.rows[0];
  if (firstRow) {
    const numKey = Object.keys(firstRow).find((k) => typeof firstRow[k] === 'number');
    if (numKey) return numKey;
  }
  return '';
});

const numericSeries = computed<number[]>(() => {
  const rows = props.dataState.rows || [];
  const field = metricField.value;
  if (!rows.length || !field) return [];
  return rows
    .map((r) => Number(r[field]))
    .filter((n) => !Number.isNaN(n) && Number.isFinite(n));
});

const rowCount = computed(() => numericSeries.value.length);

const computedValue = computed<number | null>(() => {
  const arr = numericSeries.value;
  if (!arr.length) {
    if (props.widget.props?.staticValue !== undefined && props.widget.props?.staticValue !== '') {
      return Number(props.widget.props.staticValue);
    }
    return null;
  }
  switch (aggMode.value) {
    case 'avg':
      return arr.reduce((a, b) => a + b, 0) / arr.length;
    case 'max':
      return Math.max(...arr);
    case 'min':
      return Math.min(...arr);
    case 'first':
      return arr[0];
    case 'last':
      return arr[arr.length - 1];
    default:
      return arr.reduce((a, b) => a + b, 0);
  }
});

const scale = computed<MetricScale>(() => {
  const s = Number(props.widget.props?.scale || 1);
  return ([1, 1000, 10000, 1000000, 100000000].includes(s) ? s : 1) as MetricScale;
});

const scaleLabel = computed(() => SCALE_UNIT_LABELS[scale.value] || '');

const formattedValue = computed(() => {
  if (computedValue.value === null) return '-';
  return formatMetricValue(computedValue.value, {
    type: 'number',
    scale: scale.value,
    decimals: Number(props.widget.props?.decimals ?? 2),
    useGrouping: true,
    prefix: String(props.widget.props?.prefix ?? ''),
    suffix: String(props.widget.props?.suffix ?? ''),
  });
});

const deltaPct = computed<number | null>(() => {
  const arr = numericSeries.value;
  if (arr.length < 2) return null;
  const prev = arr[arr.length - 2];
  const curr = arr[arr.length - 1];
  if (!prev) return null;
  return ((curr - prev) / Math.abs(prev)) * 100;
});

const deltaText = computed(() => {
  if (deltaPct.value === null) return '';
  const sign = deltaPct.value >= 0 ? '▲' : '▼';
  return `${sign} ${Math.abs(deltaPct.value).toFixed(1)}%`;
});

const deltaClass = computed(() => {
  if (deltaPct.value === null) return '';
  return deltaPct.value >= 0 ? 'up' : 'down';
});

const sparkPoints = computed(() => {
  const arr = numericSeries.value.slice(-24);
  if (arr.length < 2) return [];
  const min = Math.min(...arr);
  const max = Math.max(...arr);
  const span = Math.max(max - min, 1e-6);
  const step = 112 / (arr.length - 1);
  return arr.map((v, i) => ({
    x: 4 + i * step,
    y: 36 - ((v - min) / span) * 28,
  }));
});

const sparkLinePath = computed(() =>
  sparkPoints.value.map((p, i) => `${i === 0 ? 'M' : 'L'} ${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' ')
);

const sparkAreaPath = computed(() => {
  const pts = sparkPoints.value;
  if (pts.length < 2) return '';
  return `${sparkLinePath.value} L ${pts[pts.length - 1].x.toFixed(1)} 40 L ${pts[0].x.toFixed(1)} 40 Z`;
});
</script>

<style scoped>
.kpi-widget {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  height: 100%;
  padding: 4px 2px;
  position: relative;
}
.kpi-accent-bar {
  width: 4px;
  align-self: stretch;
  border-radius: 4px;
  flex-shrink: 0;
}
.kpi-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 4px;
}
.kpi-value-row {
  display: flex;
  align-items: baseline;
  gap: 6px;
  flex-wrap: wrap;
}
.kpi-value {
  font-size: 26px;
  font-weight: 700;
  line-height: 1.15;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
}
.kpi-unit-badge {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  background: var(--dmp-surface-subtle, #f2f3f5);
  padding: 1px 6px;
  border-radius: 4px;
}
.kpi-subtitle {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.kpi-alert-pill {
  display: inline-block;
  max-width: 100%;
  padding: 1px 7px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.kpi-alert-pill.is-critical {
  background: rgba(245, 63, 63, 0.12);
  color: #f53f3f;
}
.kpi-alert-pill.is-warning {
  background: rgba(255, 125, 0, 0.14);
  color: #d25f00;
}
.kpi-alert-pill.is-success {
  background: rgba(0, 180, 42, 0.12);
  color: #009a29;
}
.kpi-meta-line {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 11px;
  color: var(--dmp-text-secondary);
  opacity: 0.85;
}
.kpi-delta {
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.kpi-delta.up {
  color: #00b42a;
}
.kpi-delta.down {
  color: #f53f3f;
}
.kpi-spark {
  width: 110px;
  height: 44px;
  flex-shrink: 0;
}
.kpi-spark-svg {
  width: 100%;
  height: 100%;
  display: block;
}
</style>
