<template>
  <div class="geo-map-widget">
    <div v-if="regionAggList.length === 0" class="geo-empty">
      <a-empty description="暂无可映射的区域数据，请在配置面板绑定含地区维度的自助分析卡片" />
    </div>
    <div v-else class="geo-layout">
      <div ref="chartEl" class="geo-canvas" />
      <div v-if="showRankList" class="geo-rank">
        <div class="geo-rank-head">
          <span>区域排名</span>
          <span class="geo-rank-metric">{{ metricLabel }}</span>
        </div>
        <div
          v-for="(item, idx) in regionAggList"
          :key="item.region"
          class="geo-rank-row"
          :class="{ 'is-active': activeCrossValue === item.rawValue }"
          @click="triggerCrossFilter(item.rawValue)"
        >
          <span class="rank-idx" :class="{ top: idx < 3 }">{{ idx + 1 }}</span>
          <span class="rank-name" :title="item.region">{{ item.region }}</span>
          <span class="rank-val">{{ formatVal(item.value) }}</span>
        </div>
        <div class="geo-rank-tip">点击地图或榜单触发跨图联动</div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import * as echarts from 'echarts';
import { Message } from '@arco-design/web-vue';
import { formatMetricValue, type MetricScale } from '../../olap/olapTypes';
import {
  CHINA_REGIONS_MAP_NAME,
  ensureChinaRegionsMapRegistered,
  normalizeChinaRegionName,
  REGION_CENTERS,
} from '../core/chinaRegionsGeo';
import { useDashboardBus } from '../core/useDashboardBus';
import { useDashboardContainer } from '../core/useDashboardContainer';
import type { DashboardWidgetInstance, WidgetDataState } from '../core/types';

const props = defineProps<{
  widget: DashboardWidgetInstance;
  dataState: WidgetDataState;
}>();

const bus = useDashboardBus();
const container = useDashboardContainer();
const isDarkTheme = computed(() => container?.theme.value === 'dark-screen');
const chartEl = ref<HTMLDivElement | null>(null);
let chartInstance: echarts.ECharts | null = null;
let resizeObserver: ResizeObserver | null = null;

const METRIC_LABELS: Record<string, string> = {
  pay_amount: '支付金额',
  paid_order_cnt: '支付订单数',
  aov: '客单价',
  order_cnt: '下单数',
  refund_amount: '退款金额',
  gmv: '成交额',
};

const COLOR_THEMES: Record<string, { pieces: string[]; bubble: string; active: string }> = {
  blue: { pieces: ['#e8f3ff', '#94bfff', '#4080ff', '#165dff', '#0e42d2'], bubble: '#ff7d00', active: '#f77234' },
  teal: { pieces: ['#e8fffb', '#86e8dd', '#37d4cf', '#0fc6c2', '#009a9a'], bubble: '#165dff', active: '#ff7d00' },
  amber: { pieces: ['#fff7e8', '#ffd89b', '#ffb657', '#ff7d00', '#d25f00'], bubble: '#165dff', active: '#f53f3f' },
  purple: { pieces: ['#f5e8ff', '#d2a8ff', '#a871e3', '#722ed1', '#551db0'], bubble: '#0fc6c2', active: '#ff7d00' },
};

const regionField = computed(() => {
  const explicit = props.widget.props?.regionField;
  if (explicit) return String(explicit);
  const appDims = [
    ...(props.dataState.resolvedApp?.rowDims || []),
    ...(props.dataState.resolvedApp?.colDims || []),
  ];
  const geoDim = appDims.find((d) => /region|province|city|area/i.test(d));
  if (geoDim) return geoDim;
  if (appDims.length) return appDims[0];
  const first = props.dataState.rows?.[0];
  if (first) {
    const strKey = Object.keys(first).find((k) => typeof first[k] === 'string');
    if (strKey) return strKey;
  }
  return 'region_name';
});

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
  return 'pay_amount';
});

const metricLabel = computed(() => METRIC_LABELS[metricField.value] || metricField.value);
const mapStyle = computed(() => String(props.widget.props?.mapStyle || 'bubble'));
const colorThemeKey = computed(() => String(props.widget.props?.colorTheme || 'blue'));
const roamEnabled = computed(() => Boolean(props.widget.props?.roam));
const showRankList = computed(() => props.widget.props?.showRankList !== false);

const scale = computed<MetricScale>(() => {
  const s = Number(props.widget.props?.scale || 10000);
  return ([1, 1000, 10000, 1000000, 100000000].includes(s) ? s : 1) as MetricScale;
});

function formatVal(val: number): string {
  return formatMetricValue(val, {
    type: 'number',
    scale: scale.value,
    decimals: Number(props.widget.props?.decimals ?? 2),
    useGrouping: true,
    prefix: String(props.widget.props?.prefix ?? ''),
    suffix: String(props.widget.props?.suffix ?? ''),
  });
}

interface RegionAggItem {
  region: string;
  rawValue: string;
  value: number;
  pct: number;
}

const regionAggList = computed<RegionAggItem[]>(() => {
  const rows = props.dataState.rows || [];
  const rf = regionField.value;
  const mf = metricField.value;
  if (!rows.length || !rf || !mf) return [];

  const bucket = new Map<string, { value: number; rawValue: string }>();
  for (const r of rows) {
    const raw = String(r[rf] ?? '').trim();
    const region = normalizeChinaRegionName(raw);
    if (!region) continue;
    const num = Number(r[mf] ?? 0);
    if (!Number.isFinite(num)) continue;
    const prev = bucket.get(region);
    if (prev) {
      prev.value += num;
    } else {
      bucket.set(region, { value: num, rawValue: raw });
    }
  }

  const list = Array.from(bucket.entries())
    .map(([region, info]) => ({
      region,
      rawValue: info.rawValue,
      value: info.value,
      pct: 0,
    }))
    .sort((a, b) => b.value - a.value);

  const total = list.reduce((sum, item) => sum + Math.max(0, item.value), 0);
  if (total > 0) {
    for (const item of list) {
      item.pct = (item.value / total) * 100;
    }
  }
  return list;
});

const activeCrossValue = computed(() => {
  const found = bus?.crossFilters.value.find(
    (c) => c.sourceWidgetId === props.widget.id && c.dim === regionField.value
  );
  return found?.value || '';
});

function triggerCrossFilter(rawVal: string) {
  if (!bus || !rawVal) return;
  const dim = regionField.value;
  const isTogglingOff = bus.crossFilters.value.some(
    (c) => c.sourceWidgetId === props.widget.id && c.dim === dim && c.value === rawVal
  );
  bus.toggleCrossFilter({
    sourceWidgetId: props.widget.id,
    sourceTitle: props.widget.title,
    dim,
    dimLabel: '大区',
    value: rawVal,
  });
  if (isTogglingOff) {
    Message.info('已移除地图联动条件');
  } else {
    const count = bus.crossFilters.value.length;
    Message.success(
      count > 1 ? `已叠加联动：大区 = ${rawVal}（共 ${count} 项条件）` : `地图联动：大区 = ${rawVal}`
    );
  }
}

function renderChart() {
  if (!chartEl.value) return;
  ensureChinaRegionsMapRegistered(echarts);
  if (!chartInstance) {
    chartInstance = echarts.init(chartEl.value);
    chartInstance.on('click', (params: any) => {
      const name = params?.name;
      if (!name) return;
      const found = regionAggList.value.find((i) => i.region === name);
      if (found) triggerCrossFilter(found.rawValue);
    });
  }

  const list = regionAggList.value;
  const theme = COLOR_THEMES[colorThemeKey.value] || COLOR_THEMES.blue;
  const maxVal = list.length ? Math.max(...list.map((i) => i.value), 1) : 100;
  const minVal = list.length ? Math.min(...list.map((i) => i.value), 0) : 0;

  const mapData = Object.keys(REGION_CENTERS).map((region) => {
    const found = list.find((i) => i.region === region);
    const isSelected = Boolean(found && activeCrossValue.value === found.rawValue);
    return {
      name: region,
      value: found ? found.value : 0,
      pct: found ? found.pct : 0,
      rawValue: found?.rawValue || region,
      selected: isSelected,
      itemStyle: isSelected
        ? { areaColor: theme.active, borderColor: '#fff', borderWidth: 2 }
        : undefined,
    };
  });

  const scatterData =
    mapStyle.value === 'bubble'
      ? list
          .filter((item) => Boolean(REGION_CENTERS[item.region]))
          .map((item) => ({
            name: item.region,
            value: [...REGION_CENTERS[item.region], item.value],
            pct: item.pct,
            rawValue: item.rawValue,
          }))
      : [];

  const option: echarts.EChartsOption = {
    tooltip: {
      trigger: 'item',
      backgroundColor: 'rgba(29, 33, 41, 0.92)',
      borderWidth: 0,
      textStyle: { color: '#fff', fontSize: 12 },
      formatter: (params: any) => {
        const name = params.name || '';
        const found = list.find((i) => i.region === name);
        if (!found) return `<b>${name}</b><br/>暂无数据`;
        return `
          <div style="font-weight:600;margin-bottom:4px">${name}</div>
          <div>${metricLabel.value}：<b>${formatVal(found.value)}</b></div>
          <div style="opacity:0.85">全国占比：${found.pct.toFixed(1)}%</div>
          <div style="font-size:11px;opacity:0.7;margin-top:4px">点击可触发跨图联动</div>
        `;
      },
    },
    visualMap: {
      min: minVal,
      max: maxVal,
      left: 8,
      bottom: 8,
      itemWidth: 10,
      itemHeight: 68,
      text: ['高', '低'],
      textStyle: { fontSize: 11, color: '#86909c' },
      calculable: false,
      inRange: {
        color: theme.pieces,
      },
      seriesIndex: [0],
    },
    geo: {
      map: CHINA_REGIONS_MAP_NAME,
      roam: roamEnabled.value,
      zoom: 1.15,
      center: [104.5, 36.2],
      itemStyle: {
        areaColor: isDarkTheme.value ? '#162447' : '#f2f3f5',
        borderColor: isDarkTheme.value ? '#38bdf8' : '#ffffff',
        borderWidth: isDarkTheme.value ? 1.1 : 1.4,
      },
      emphasis: {
        label: { show: true, color: isDarkTheme.value ? '#f8fafc' : '#1d2129', fontWeight: 600 },
        itemStyle: { areaColor: theme.active },
      },
      label: {
        show: true,
        fontSize: 11,
        color: isDarkTheme.value ? '#e2e8f0' : '#1d2129',
      },
    },
    series: [
      {
        name: metricLabel.value,
        type: 'map',
        geoIndex: 0,
        data: mapData,
      },
      ...(mapStyle.value === 'bubble'
        ? [
            {
              name: `${metricLabel.value}气泡`,
              type: 'effectScatter' as const,
              coordinateSystem: 'geo' as const,
              rippleEffect: { brushType: 'stroke' as const, scale: 3.2 },
              symbolSize: (val: any) => {
                const v = Array.isArray(val) ? Number(val[2] || 0) : 0;
                const ratio = maxVal > 0 ? Math.sqrt(Math.max(0, v) / maxVal) : 0.4;
                return Math.max(8, Math.min(24, 8 + ratio * 16));
              },
              itemStyle: {
                color: theme.bubble,
                shadowBlur: 8,
                shadowColor: 'rgba(0,0,0,0.2)',
              },
              data: scatterData,
              zlevel: 2,
            },
          ]
        : []),
    ],
  };

  chartInstance.setOption(option, true);
}

watch(
  () => [
    regionAggList.value,
    mapStyle.value,
    colorThemeKey.value,
    roamEnabled.value,
    activeCrossValue.value,
    isDarkTheme.value,
    scale.value,
    props.widget.props?.decimals,
    props.widget.props?.prefix,
    props.widget.props?.suffix,
  ],
  () => {
    if (regionAggList.value.length) {
      requestAnimationFrame(() => renderChart());
    }
  },
  { deep: true }
);

onMounted(() => {
  if (regionAggList.value.length) renderChart();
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
.geo-map-widget {
  width: 100%;
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.geo-empty {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}
.geo-layout {
  flex: 1;
  min-height: 0;
  display: flex;
  gap: 10px;
}
.geo-canvas {
  flex: 1;
  min-width: 0;
  min-height: 200px;
  height: 100%;
}
.geo-rank {
  width: 170px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding-left: 10px;
  border-left: 1px solid var(--dmp-border, #e5e6eb);
  overflow-y: auto;
}
:global(.bp-mobile) .geo-layout {
  flex-direction: column;
}
:global(.bp-mobile) .geo-canvas {
  min-height: 190px;
}
:global(.bp-mobile) .geo-rank {
  width: 100%;
  max-height: 120px;
  padding-left: 0;
  padding-top: 8px;
  border-left: none;
  border-top: 1px solid var(--dmp-border, #e5e6eb);
}
.geo-rank-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--dmp-text-secondary, #4e5969);
  margin-bottom: 2px;
}
.geo-rank-metric {
  font-weight: 500;
  opacity: 0.85;
}
.geo-rank-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 6px;
  border-radius: 5px;
  font-size: 12px;
  cursor: pointer;
  transition: background 0.14s ease;
}
.geo-rank-row:hover {
  background: rgba(22, 93, 255, 0.08);
}
.geo-rank-row.is-active {
  background: rgba(247, 114, 52, 0.14);
  font-weight: 600;
}
.rank-idx {
  width: 16px;
  height: 16px;
  border-radius: 4px;
  background: var(--dmp-surface-subtle, #f2f3f5);
  color: var(--dmp-text-secondary, #4e5969);
  font-size: 10.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.rank-idx.top {
  background: #165dff;
  color: #fff;
}
.rank-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--dmp-text, #1d2129);
}
.rank-val {
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  color: var(--dmp-text, #1d2129);
}
.geo-rank-tip {
  margin-top: auto;
  padding-top: 4px;
  font-size: 10.5px;
  color: var(--dmp-text-secondary, #86909c);
}
</style>
