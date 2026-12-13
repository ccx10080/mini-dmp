<template>
  <div v-if="rows.length && numericColumns.length" class="olap-chart-panel">
    <div class="chart-toolbar">
      <a-space size="small" wrap>
        <a-select
          :model-value="activeMetric"
          size="small"
          style="width: 176px"
          @update:model-value="(v: any) => emit('update:activeMetric', String(v))"
        >
          <a-option v-for="m in numericColumns" :key="m" :value="m">
            主指标：{{ metricNameMap[m] || m }}
          </a-option>
        </a-select>

        <a-select
          v-if="(chartKind === 'combo' || chartKind === 'scatter') && numericColumns.length > 1"
          v-model="secondaryMetric"
          size="small"
          style="width: 176px"
        >
          <a-option v-for="m in numericColumns" :key="m" :value="m">
            {{ chartKind === 'scatter' ? 'Y 轴' : '副指标' }}：{{ metricNameMap[m] || m }}
          </a-option>
        </a-select>
      </a-space>

      <a-space size="small" wrap>
        <a-checkbox
          v-if="['bar', 'bar_stack', 'hbar', 'line', 'area', 'combo'].includes(chartKind)"
          v-model="showAvgLine"
        >
          <span style="font-size: 12.5px">均值参考线</span>
        </a-checkbox>
        <a-input-number
          v-if="['bar', 'bar_stack', 'hbar', 'line', 'area', 'combo'].includes(chartKind)"
          v-model="alertThreshold"
          size="small"
          placeholder="预警线"
          style="width: 108px"
          hide-button
        />
        <a-checkbox v-model="showLabels">
          <span style="font-size: 12.5px">数据标签</span>
        </a-checkbox>
        <a-button size="small" type="outline" @click="exportPng">导出高清 PNG</a-button>
      </a-space>
    </div>

    <div ref="chartEl" class="echarts-canvas" />
  </div>
  <a-empty v-else description="当前查询结果无数值指标列可绘图" />
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import * as echarts from 'echarts/core';
import {
  BarChart,
  FunnelChart,
  HeatmapChart,
  LineChart,
  PieChart,
  ScatterChart,
} from 'echarts/charts';
import {
  DataZoomComponent,
  GridComponent,
  LegendComponent,
  MarkLineComponent,
  TitleComponent,
  TooltipComponent,
  VisualMapComponent,
} from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';
import { formatMetricValue, SERIES_COLORS, type OlapChartKind } from './olapTypes';

echarts.use([
  BarChart,
  LineChart,
  PieChart,
  ScatterChart,
  FunnelChart,
  HeatmapChart,
  TitleComponent,
  TooltipComponent,
  LegendComponent,
  GridComponent,
  DataZoomComponent,
  VisualMapComponent,
  MarkLineComponent,
  CanvasRenderer,
]);

const props = defineProps<{
  rows: any[];
  rowDims: string[];
  colDims: string[];
  numericColumns: string[];
  activeMetric: string;
  chartKind: OlapChartKind;
  modelCode: string;
  dimNameMap: Record<string, string>;
  metricNameMap: Record<string, string>;
}>();

const emit = defineEmits<{
  (e: 'update:chartKind', val: OlapChartKind): void;
  (e: 'update:activeMetric', val: string): void;
  (e: 'drill', primaryVal: string): void;
}>();

const chartEl = ref<HTMLDivElement | null>(null);
const showAvgLine = ref(false);
const showLabels = ref(false);
const alertThreshold = ref<number | undefined>(undefined);
const secondaryMetric = ref<string>('');

let chartInst: echarts.ECharts | null = null;
let resizeObserver: ResizeObserver | null = null;

watch(
  () => [props.numericColumns, props.activeMetric],
  () => {
    const others = props.numericColumns.filter((m) => m !== props.activeMetric);
    if (!secondaryMetric.value || !props.numericColumns.includes(secondaryMetric.value)) {
      secondaryMetric.value = others[0] || props.activeMetric || '';
    }
  },
  { immediate: true }
);

const allDims = computed(() => Array.from(new Set([...props.rowDims, ...props.colDims])));

function isDarkTheme(): boolean {
  return document.body.getAttribute('arco-theme') === 'dark' || document.documentElement.classList.contains('dark');
}

function buildMarkLine(): any {
  const data: any[] = [];
  if (showAvgLine.value) {
    data.push({ type: 'average', name: '均值', lineStyle: { color: '#722ed1', type: 'dashed' } });
  }
  if (alertThreshold.value !== undefined && alertThreshold.value !== null && !Number.isNaN(alertThreshold.value)) {
    data.push({
      yAxis: alertThreshold.value,
      name: '预警线',
      lineStyle: { color: '#f53f3f', type: 'dashed', width: 1.8 },
      label: { formatter: `预警: ${formatMetricValue(alertThreshold.value)}` },
    });
  }
  return data.length ? { silent: true, symbol: 'none', data } : undefined;
}

function buildOption(): any {
  const rows = props.rows;
  const mKey = props.activeMetric || props.numericColumns[0];
  if (!rows.length || !mKey) return {};

  const dark = isDarkTheme();
  const textColor = dark ? '#c9cdd4' : '#4e5969';
  const splitLineColor = dark ? 'rgba(255,255,255,0.08)' : '#e5e6eb';
  const mLabel = props.metricNameMap[mKey] || mKey;
  const dims = allDims.value;
  const xDim = dims.find((d) => d.includes('date') || d.includes('time')) || dims[0];
  const sDim = dims.find((d) => d !== xDim);
  const kind = props.chartKind;

  // 1) Donut / Pie
  if (kind === 'donut') {
    const items = rows
      .map((r, i) => ({
        name: dims.length ? dims.map((d) => String(r[d] ?? '')).join(' · ') : `#${i + 1}`,
        primaryVal: dims.length ? String(r[dims[0]] ?? '') : '',
        value: Math.max(0, Number(r[mKey] || 0)),
      }))
      .filter((it) => it.value > 0)
      .sort((a, b) => b.value - a.value)
      .slice(0, 12);

    return {
      color: SERIES_COLORS,
      tooltip: {
        trigger: 'item',
        formatter: (p: any) => `${p.name}<br/>${mLabel}: <b>${formatMetricValue(p.value)}</b> (${p.percent}%)`,
      },
      legend: { type: 'scroll', orient: 'vertical', right: 12, top: 'middle', textStyle: { color: textColor, fontSize: 12 } },
      series: [
        {
          name: mLabel,
          type: 'pie',
          radius: ['46%', '72%'],
          center: ['38%', '50%'],
          itemStyle: { borderRadius: 6, borderColor: dark ? '#232324' : '#fff', borderWidth: 2 },
          label: { show: showLabels.value, formatter: '{b}: {d}%', color: textColor },
          data: items,
        },
      ],
    };
  }

  // 2) Funnel
  if (kind === 'funnel') {
    const items = rows
      .map((r, i) => ({
        name: dims.length ? dims.map((d) => String(r[d] ?? '')).join(' · ') : `#${i + 1}`,
        primaryVal: dims.length ? String(r[dims[0]] ?? '') : '',
        value: Math.max(0, Number(r[mKey] || 0)),
      }))
      .sort((a, b) => b.value - a.value)
      .slice(0, 10);

    return {
      color: SERIES_COLORS,
      tooltip: {
        trigger: 'item',
        formatter: (p: any) => `${p.name}<br/>${mLabel}: <b>${formatMetricValue(p.value)}</b>`,
      },
      legend: { type: 'scroll', bottom: 4, textStyle: { color: textColor, fontSize: 12 } },
      series: [
        {
          name: mLabel,
          type: 'funnel',
          left: '14%',
          top: 20,
          bottom: 40,
          width: '72%',
          sort: 'descending',
          gap: 3,
          label: { show: true, position: 'inside', formatter: '{b}: {c}' },
          data: items,
        },
      ],
    };
  }

  // 3) Scatter (X = activeMetric, Y = secondaryMetric)
  if (kind === 'scatter') {
    const yKey = secondaryMetric.value || props.numericColumns[1] || mKey;
    const yLabel = props.metricNameMap[yKey] || yKey;
    const points = rows.slice(0, 300).map((r, i) => ({
      name: dims.length ? dims.map((d) => String(r[d] ?? '')).join(' · ') : `#${i + 1}`,
      primaryVal: dims.length ? String(r[dims[0]] ?? '') : '',
      value: [Number(r[mKey] || 0), Number(r[yKey] || 0)],
    }));

    return {
      color: SERIES_COLORS,
      tooltip: {
        trigger: 'item',
        formatter: (p: any) =>
          `<b>${p.data.name}</b><br/>${mLabel}: ${formatMetricValue(p.data.value[0])}<br/>${yLabel}: ${formatMetricValue(p.data.value[1])}`,
      },
      grid: { left: 64, right: 28, top: 28, bottom: 48 },
      xAxis: {
        type: 'value',
        name: mLabel,
        nameLocation: 'middle',
        nameGap: 28,
        axisLabel: { color: textColor, formatter: (v: number) => formatMetricValue(v, 'compact') },
        splitLine: { lineStyle: { color: splitLineColor, type: 'dashed' } },
      },
      yAxis: {
        type: 'value',
        name: yLabel,
        axisLabel: { color: textColor, formatter: (v: number) => formatMetricValue(v, 'compact') },
        splitLine: { lineStyle: { color: splitLineColor, type: 'dashed' } },
      },
      series: [
        {
          type: 'scatter',
          symbolSize: 11,
          itemStyle: { opacity: 0.82 },
          label: { show: showLabels.value, position: 'top', formatter: (p: any) => p.data.name, fontSize: 10, color: textColor },
          data: points,
        },
      ],
    };
  }

  // 4) Heatmap (2D matrix)
  if (kind === 'heatmap') {
    const dimX = dims[0];
    const dimY = dims[1];
    const xCats = Array.from(new Set(rows.map((r, i) => (dimX ? String(r[dimX] ?? '空') : `#${i + 1}`)))).slice(0, 30);
    const yCats = dimY
      ? Array.from(new Set(rows.map((r) => String(r[dimY] ?? '空')))).slice(0, 20)
      : [mLabel];
    const cellMap = new Map<string, number>();
    let maxVal = 0;
    let minVal = Infinity;
    for (const r of rows) {
      const xk = dimX ? String(r[dimX] ?? '空') : '#1';
      const yk = dimY ? String(r[dimY] ?? '空') : mLabel;
      const xi = xCats.indexOf(xk);
      const yi = yCats.indexOf(yk);
      if (xi < 0 || yi < 0) continue;
      const key = `${xi}_${yi}`;
      const nv = (cellMap.get(key) || 0) + Number(r[mKey] || 0);
      cellMap.set(key, nv);
    }
    const data: Array<[number, number, number]> = [];
    for (let xi = 0; xi < xCats.length; xi++) {
      for (let yi = 0; yi < yCats.length; yi++) {
        const v = cellMap.get(`${xi}_${yi}`) || 0;
        if (v > maxVal) maxVal = v;
        if (v < minVal) minVal = v;
        data.push([xi, yi, v]);
      }
    }
    if (!Number.isFinite(minVal)) minVal = 0;

    return {
      tooltip: {
        position: 'top',
        formatter: (p: any) =>
          `${xCats[p.data[0]]} × ${yCats[p.data[1]]}<br/>${mLabel}: <b>${formatMetricValue(p.data[2])}</b>`,
      },
      grid: { left: 90, right: 30, top: 20, bottom: 56 },
      xAxis: { type: 'category', data: xCats, splitArea: { show: true }, axisLabel: { color: textColor, rotate: xCats.length > 8 ? 24 : 0 } },
      yAxis: { type: 'category', data: yCats, splitArea: { show: true }, axisLabel: { color: textColor } },
      visualMap: {
        min: minVal,
        max: Math.max(maxVal, 1),
        calculable: true,
        orient: 'horizontal',
        left: 'center',
        bottom: 4,
        inRange: { color: ['#e8f3ff', '#94bfff', '#4080ff', '#165dff', '#0e42d2'] },
        textStyle: { color: textColor, fontSize: 11 },
      },
      series: [
        {
          name: mLabel,
          type: 'heatmap',
          data,
          label: { show: showLabels.value || (xCats.length * yCats.length <= 40), formatter: (p: any) => formatMetricValue(p.data[2], 'compact'), fontSize: 10 },
          emphasis: { itemStyle: { shadowBlur: 8, shadowColor: 'rgba(0,0,0,0.25)' } },
        },
      ],
    };
  }

  // 5) Dual-axis Combo (Bar + Secondary Line)
  if (kind === 'combo') {
    const lineKey = secondaryMetric.value && secondaryMetric.value !== mKey
      ? secondaryMetric.value
      : props.numericColumns.find((m) => m !== mKey) || '';
    const lineLabel = lineKey ? props.metricNameMap[lineKey] || lineKey : '';
    const sliced = rows.slice(0, 40);
    const categories = sliced.map((r, i) => (dims.length ? dims.map((d) => String(r[d] ?? '')).join(' · ') : `#${i + 1}`));
    const primaryVals = sliced.map((r) => (dims.length ? String(r[dims[0]] ?? '') : ''));
    const barVals = sliced.map((r, idx) => ({ value: Number(r[mKey] || 0), primaryVal: primaryVals[idx] }));
    const lineVals = lineKey ? sliced.map((r) => Number(r[lineKey] || 0)) : [];

    const series: any[] = [
      {
        name: mLabel,
        type: 'bar',
        barMaxWidth: 34,
        itemStyle: { borderRadius: [4, 4, 0, 0] },
        label: { show: showLabels.value, position: 'top', formatter: (p: any) => formatMetricValue(p.value, 'compact'), fontSize: 10, color: textColor },
        markLine: buildMarkLine(),
        data: barVals,
      },
    ];
    if (lineKey) {
      series.push({
        name: lineLabel,
        type: 'line',
        yAxisIndex: 1,
        smooth: true,
        symbolSize: 6,
        lineStyle: { width: 2.5 },
        data: lineVals,
      });
    }

    return {
      color: ['#165dff', '#ff7d00'],
      tooltip: { trigger: 'axis', axisPointer: { type: 'cross' } },
      legend: { top: 2, textStyle: { color: textColor, fontSize: 12 } },
      grid: { left: 60, right: lineKey ? 60 : 24, top: 38, bottom: categories.length > 12 ? 62 : 36 },
      dataZoom: categories.length > 12 ? [{ type: 'inside' }, { type: 'slider', height: 16, bottom: 6 }] : undefined,
      xAxis: { type: 'category', data: categories, axisLabel: { color: textColor, rotate: categories.length > 8 ? 20 : 0 } },
      yAxis: [
        { type: 'value', name: mLabel, axisLabel: { color: textColor, formatter: (v: number) => formatMetricValue(v, 'compact') }, splitLine: { lineStyle: { color: splitLineColor, type: 'dashed' } } },
        ...(lineKey
          ? [{ type: 'value', name: lineLabel, axisLabel: { color: textColor, formatter: (v: number) => formatMetricValue(v, 'compact') }, splitLine: { show: false } }]
          : []),
      ],
      series,
    };
  }

  // 6) Multi-series Bar / Stacked Bar / Horizontal Bar / Line / Stacked Area
  const xCats = Array.from(new Set(rows.map((r, i) => (xDim ? String(r[xDim] ?? '空') : `#${i + 1}`))));
  if (xDim && (xDim.includes('date') || xDim.includes('time'))) {
    xCats.sort();
  }
  const sCats = sDim
    ? Array.from(new Set(rows.map((r) => String(r[sDim] ?? '默认')))).slice(0, 10)
    : [mLabel];

  const agg: Record<string, Record<string, number>> = {};
  for (const r of rows) {
    const xk = xDim ? String(r[xDim] ?? '空') : '#1';
    const sk = sDim ? String(r[sDim] ?? '默认') : sCats[0];
    if (!sCats.includes(sk)) continue;
    if (!agg[sk]) agg[sk] = {};
    agg[sk][xk] = (agg[sk][xk] || 0) + Number(r[mKey] || 0);
  }

  const isHorizontal = kind === 'hbar';
  const isStacked = kind === 'bar_stack' || kind === 'area';
  const echartType = kind === 'line' || kind === 'area' ? 'line' : 'bar';
  const needZoom = xCats.length > 14;

  const series = sCats.map((sk, idx) => ({
    name: sk,
    type: echartType,
    stack: isStacked ? 'total' : undefined,
    smooth: echartType === 'line',
    areaStyle: kind === 'area' ? { opacity: 0.24 } : undefined,
    barMaxWidth: 32,
    itemStyle: echartType === 'bar' ? { borderRadius: isHorizontal ? [0, 4, 4, 0] : [4, 4, 0, 0] } : undefined,
    label: {
      show: showLabels.value,
      position: isHorizontal ? 'right' : 'top',
      formatter: (p: any) => formatMetricValue(p.value, 'compact'),
      fontSize: 10,
      color: textColor,
    },
    markLine: idx === 0 ? buildMarkLine() : undefined,
    data: xCats.map((xk) => ({
      value: agg[sk]?.[xk] ?? 0,
      primaryVal: xk,
    })),
  }));

  const categoryAxis = {
    type: 'category',
    data: xCats,
    axisLabel: {
      color: textColor,
      rotate: !isHorizontal && xCats.length > 8 ? 22 : 0,
      width: isHorizontal ? 120 : 90,
      overflow: 'truncate',
    },
  };
  const valueAxis = {
    type: 'value',
    axisLabel: { color: textColor, formatter: (v: number) => formatMetricValue(v, 'compact') },
    splitLine: { lineStyle: { color: splitLineColor, type: 'dashed' } },
  };

  return {
    color: SERIES_COLORS,
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: echartType === 'bar' ? 'shadow' : 'line' },
    },
    legend: sCats.length > 1 ? { type: 'scroll', top: 2, textStyle: { color: textColor, fontSize: 12 } } : undefined,
    grid: {
      left: isHorizontal ? 130 : 60,
      right: 28,
      top: sCats.length > 1 ? 36 : 22,
      bottom: needZoom ? 58 : 34,
    },
    dataZoom: needZoom
      ? isHorizontal
        ? [{ type: 'inside', yAxisIndex: 0 }, { type: 'slider', yAxisIndex: 0, width: 14, right: 4 }]
        : [{ type: 'inside' }, { type: 'slider', height: 16, bottom: 6 }]
      : undefined,
    xAxis: isHorizontal ? valueAxis : categoryAxis,
    yAxis: isHorizontal ? categoryAxis : valueAxis,
    series,
  };
}

function renderChart() {
  if (!chartEl.value) return;
  if (!chartInst) {
    chartInst = echarts.init(chartEl.value);
    chartInst.on('click', (params: any) => {
      const primaryVal = params?.data?.primaryVal || params?.name || '';
      if (primaryVal) emit('drill', String(primaryVal));
    });
  }
  const opt = buildOption();
  chartInst.clear();
  chartInst.setOption(opt, true);
}

function exportPng() {
  if (!chartInst) {
    Message.warning('当前暂无可导出的图表');
    return;
  }
  const url = chartInst.getDataURL({
    type: 'png',
    pixelRatio: 2,
    backgroundColor: isDarkTheme() ? '#17171a' : '#ffffff',
  });
  const a = document.createElement('a');
  a.href = url;
  a.download = `${props.modelCode}_${props.chartKind}.png`;
  a.click();
  Message.success('已导出 2x 高清图表 PNG');
}

watch(
  () => [
    props.rows,
    props.rowDims,
    props.colDims,
    props.activeMetric,
    props.chartKind,
    secondaryMetric.value,
    showAvgLine.value,
    showLabels.value,
    alertThreshold.value,
  ],
  async () => {
    await nextTick();
    renderChart();
  },
  { deep: false }
);

onMounted(async () => {
  await nextTick();
  renderChart();
  if (chartEl.value && typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      chartInst?.resize();
    });
    resizeObserver.observe(chartEl.value);
  }
});

onBeforeUnmount(() => {
  resizeObserver?.disconnect();
  chartInst?.dispose();
  chartInst = null;
});
</script>

<style scoped>
.olap-chart-panel {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.chart-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}
.chart-hint {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  opacity: 0.78;
}
.echarts-canvas {
  width: 100%;
  height: 390px;
}
</style>
