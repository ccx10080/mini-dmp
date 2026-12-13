<template>
  <div class="gauge-widget">
    <div ref="chartEl" class="gauge-canvas" />
    <div class="gauge-footer">
      <span v-if="subtitle" class="gauge-subtitle" :title="subtitle">{{ subtitle }}</span>
      <span class="gauge-target-info">
        目标：<strong>{{ formattedTarget }}</strong>
        <span class="gauge-status-pill" :style="{ background: statusColor + '1a', color: statusColor }">
          {{ statusLabel }} · {{ attainmentPct.toFixed(1) }}%
        </span>
      </span>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import * as echarts from 'echarts';
import { formatMetricValue, type MetricScale } from '../../olap/olapTypes';
import { useDashboardContainer } from '../core/useDashboardContainer';
import type { DashboardWidgetInstance, WidgetDataState } from '../core/types';

const props = defineProps<{
  widget: DashboardWidgetInstance;
  dataState: WidgetDataState;
}>();

const container = useDashboardContainer();
const isDarkTheme = computed(() => container?.theme.value === 'dark-screen');

const chartEl = ref<HTMLDivElement | null>(null);
let chartInstance: echarts.ECharts | null = null;
let resizeObserver: ResizeObserver | null = null;

const aggMode = computed(() => String(props.widget.props?.aggMode || 'sum'));
const gaugeStyle = computed(() => String(props.widget.props?.gaugeStyle || 'ring'));
const subtitle = computed(() => String(props.widget.props?.subtitle || ''));
const warnPct = computed(() => Math.max(1, Math.min(99, Number(props.widget.props?.warnPct ?? 60))));
const goodPct = computed(() => Math.max(warnPct.value + 1, Math.min(100, Number(props.widget.props?.goodPct ?? 85))));

const metricField = computed(() => {
  const explicit = props.widget.props?.metricField;
  if (explicit) return String(explicit);
  const appMetrics = props.dataState.resolvedApp?.metrics;
  if (appMetrics?.length) return appMetrics[0];
  const first = props.dataState.rows?.[0];
  if (first) {
    const numKey = Object.keys(first).find((k) => typeof first[k] === 'number');
    if (numKey) return numKey;
  }
  return '';
});

const rawValue = computed<number>(() => {
  const rows = props.dataState.rows || [];
  const field = metricField.value;
  if (!rows.length || !field) {
    return Number(props.widget.props?.staticValue ?? 0) || 0;
  }
  const arr = rows
    .map((r) => Number(r[field]))
    .filter((n) => Number.isFinite(n));
  if (!arr.length) return 0;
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

const minValue = computed(() => Number(props.widget.props?.minValue ?? 0));

const targetValue = computed(() => {
  const explicit = Number(props.widget.props?.targetValue ?? 0);
  if (explicit > minValue.value) return explicit;
  // 若未手填目标值，自动按当前值上浮 25% 并取整作为默认满刻度，保证视觉合理
  const base = Math.max(rawValue.value * 1.25, 100);
  const mag = Math.pow(10, Math.max(0, Math.floor(Math.log10(base)) - 1));
  return Math.ceil(base / mag) * mag;
});

const attainmentPct = computed(() => {
  const span = Math.max(targetValue.value - minValue.value, 1e-6);
  return Math.max(0, ((rawValue.value - minValue.value) / span) * 100);
});

const statusColor = computed(() => {
  if (attainmentPct.value >= goodPct.value) return '#00b42a';
  if (attainmentPct.value >= warnPct.value) return '#ff7d00';
  return '#f53f3f';
});

const statusLabel = computed(() => {
  if (attainmentPct.value >= 100) return '超额完成';
  if (attainmentPct.value >= goodPct.value) return '健康达标';
  if (attainmentPct.value >= warnPct.value) return '接近目标';
  return '需重点关注';
});

const scale = computed<MetricScale>(() => {
  const s = Number(props.widget.props?.scale || 10000);
  return ([1, 1000, 10000, 1000000, 100000000].includes(s) ? s : 1) as MetricScale;
});

function formatNum(v: number): string {
  return formatMetricValue(v, {
    type: 'number',
    scale: scale.value,
    decimals: Number(props.widget.props?.decimals ?? 1),
    useGrouping: true,
    prefix: String(props.widget.props?.prefix ?? ''),
    suffix: String(props.widget.props?.suffix ?? ''),
  });
}

const formattedValue = computed(() => formatNum(rawValue.value));
const formattedTarget = computed(() => formatNum(targetValue.value));

function renderGauge() {
  if (!chartEl.value) return;
  if (!chartInstance) {
    chartInstance = echarts.init(chartEl.value);
  }

  const clampedVal = Math.max(minValue.value, Math.min(targetValue.value, rawValue.value));
  const warnRatio = warnPct.value / 100;
  const goodRatio = goodPct.value / 100;

  const isDial = gaugeStyle.value === 'dial';

  const option: echarts.EChartsOption = {
    tooltip: {
      formatter: () =>
        `当前值：<b>${formattedValue.value}</b><br/>目标值：${formattedTarget.value}<br/>达成率：<b>${attainmentPct.value.toFixed(1)}%</b>`,
    },
    series: [
      isDial
        ? {
            type: 'gauge',
            center: ['50%', '58%'],
            radius: '90%',
            startAngle: 205,
            endAngle: -25,
            min: minValue.value,
            max: targetValue.value,
            splitNumber: 4,
            axisLine: {
              lineStyle: {
                width: 12,
                color: [
                  [warnRatio, '#f53f3f'],
                  [goodRatio, '#ff7d00'],
                  [1, '#00b42a'],
                ],
              },
            },
            pointer: {
              length: '58%',
              width: 5,
              itemStyle: { color: statusColor.value },
            },
            axisTick: { distance: -12, length: 5, lineStyle: { color: '#fff', width: 1 } },
            splitLine: { distance: -12, length: 12, lineStyle: { color: '#fff', width: 2 } },
            axisLabel: {
              color: '#86909c',
              distance: 16,
              fontSize: 10,
              formatter: (v: number) => `${Math.round(((v - minValue.value) / Math.max(targetValue.value - minValue.value, 1)) * 100)}%`,
            },
            detail: {
              valueAnimation: true,
              offsetCenter: [0, '36%'],
              formatter: () => formattedValue.value,
              color: statusColor.value,
              fontSize: 20,
              fontWeight: 700,
            },
            data: [{ value: clampedVal }],
          }
        : {
            type: 'gauge',
            center: ['50%', '56%'],
            radius: '88%',
            startAngle: 210,
            endAngle: -30,
            min: minValue.value,
            max: targetValue.value,
            progress: {
              show: true,
              roundCap: true,
              width: 14,
              itemStyle: { color: statusColor.value },
            },
            pointer: { show: false },
            axisLine: {
              roundCap: true,
              lineStyle: {
                width: 14,
                color: [[1, isDarkTheme.value ? 'rgba(148, 163, 184, 0.22)' : 'rgba(134, 144, 156, 0.18)']],
              },
            },
            axisTick: { show: false },
            splitLine: { show: false },
            axisLabel: { show: false },
            title: {
              offsetCenter: [0, '26%'],
              fontSize: 11.5,
              color: isDarkTheme.value ? '#94a3b8' : '#86909c',
            },
            detail: {
              valueAnimation: true,
              offsetCenter: [0, '-4%'],
              formatter: () => formattedValue.value,
              color: statusColor.value,
              fontSize: 22,
              fontWeight: 700,
            },
            data: [{ value: clampedVal, name: `目标达成 ${attainmentPct.value.toFixed(1)}%` }],
          },
    ],
  };

  chartInstance.setOption(option, true);
}

watch(
  () => [
    rawValue.value,
    targetValue.value,
    minValue.value,
    gaugeStyle.value,
    warnPct.value,
    goodPct.value,
    isDarkTheme.value,
    scale.value,
    props.widget.props?.decimals,
    props.widget.props?.prefix,
    props.widget.props?.suffix,
  ],
  () => {
    requestAnimationFrame(() => renderGauge());
  }
);

onMounted(() => {
  renderGauge();
  if (chartEl.value && typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      chartInstance?.resize();
    });
    resizeObserver.observe(chartEl.value);
  }
});

onBeforeUnmount(() => {
  resizeObserver?.disconnect();
  resizeObserver = null;
  chartInstance?.dispose();
  chartInstance = null;
});
</script>

<style scoped>
.gauge-widget {
  width: 100%;
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.gauge-canvas {
  flex: 1;
  min-height: 150px;
  width: 100%;
}
.gauge-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-top: 4px;
  border-top: 1px dashed var(--dmp-border, #e5e6eb);
  font-size: 11.5px;
  color: var(--dmp-text-secondary, #4e5969);
  flex-shrink: 0;
  flex-wrap: wrap;
}
.gauge-subtitle {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 140px;
}
.gauge-target-info {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: auto;
  font-variant-numeric: tabular-nums;
}
.gauge-status-pill {
  padding: 1px 6px;
  border-radius: 10px;
  font-size: 11px;
  font-weight: 600;
}
</style>
