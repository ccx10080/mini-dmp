<template>
  <div class="adhoc-embed-widget" :class="{ 'is-compact': compactToolbar }">
    <div v-if="resolvedApp" class="embed-subbar">
      <a-space size="mini" wrap>
        <a-radio-group v-model="localDisplayMode" type="button" size="mini">
          <a-radio value="chart">图表</a-radio>
          <a-radio value="pivot" :disabled="!canPivot">透视表</a-radio>
        </a-radio-group>
        <a-select
          v-if="localDisplayMode === 'chart'"
          v-model="localChartKind"
          size="mini"
          style="width: 108px"
        >
          <a-option value="bar">柱状图</a-option>
          <a-option value="bar_stack">堆叠柱状</a-option>
          <a-option value="hbar">条形图</a-option>
          <a-option value="line">折线图</a-option>
          <a-option value="area">面积图</a-option>
          <a-option value="donut">环形图</a-option>
          <a-option value="combo">双轴组合</a-option>
          <a-option value="funnel">漏斗图</a-option>
          <a-option value="heatmap">热力图</a-option>
        </a-select>
        <a-radio-group
          v-model="interactionMode"
          type="button"
          size="mini"
          title="切换点击图表元素时的交互行为：跨图叠加联动 或 卡片内维度下钻"
        >
          <a-radio value="cross">联动</a-radio>
          <a-radio value="drill">下钻</a-radio>
        </a-radio-group>
      </a-space>
      <span class="embed-model-tag">{{ resolvedApp.modelCode }}</span>
    </div>

    <!-- 卡片内下钻路径面包屑 -->
    <div v-if="drillStack.length" class="drill-breadcrumb">
      <div class="drill-crumbs">
        <span class="drill-badge">下钻中</span>
        <span
          v-for="(step, idx) in drillStack"
          :key="`${step.dim}_${idx}`"
          class="drill-crumb-item"
        >
          <span v-if="idx > 0" class="drill-sep">›</span>
          <span>{{ step.dimLabel }}={{ step.value }}</span>
        </span>
        <span class="drill-sep">→</span>
        <span class="drill-cur-dim">按「{{ dimNameMap[currentDrillDim] || currentDrillDim }}」展开</span>
      </div>
      <a-space size="mini">
        <a-button size="mini" type="text" @click="drillUp">上一层</a-button>
        <a-button size="mini" type="text" @click="resetDrill">重置</a-button>
        <a-button size="mini" type="text" status="success" @click="openSliceDrillthrough">
          明细
        </a-button>
      </a-space>
    </div>

    <div class="embed-stage">
      <a-spin :loading="drillLoading" class="embed-spin">
        <OlapPivotTable
          v-if="localDisplayMode === 'pivot' && pivotModel"
          :pivot-data="pivotModel"
          :model-code="resolvedApp?.modelCode || 'dashboard'"
          :metric-name-map="metricNameMap"
          :metric-unit-map="{}"
          :metric-formats="metricFormats"
          :free-drill-dims="[]"
          :read-only="false"
          :allow-export="true"
          :allow-drillthrough="true"
          scroll-max-height="100%"
          @drill="onChartElementClick"
          @cell-drillthrough="onPivotCellDrillthrough"
        />

        <OlapChartPanel
          v-else-if="effectiveRows.length && numericColumns.length"
          :rows="effectiveRows"
          :row-dims="effectiveRowDims"
          :col-dims="effectiveColDims"
          :numeric-columns="numericColumns"
          :active-metric="localActiveMetric"
          :chart-kind="localChartKind"
          :model-code="resolvedApp?.modelCode || 'dashboard'"
          :dim-name-map="dimNameMap"
          :metric-name-map="metricNameMap"
          @update:chart-kind="(v) => (localChartKind = v)"
          @update:active-metric="(v) => (localActiveMetric = v)"
          @drill="onChartElementClick"
        />

        <a-empty v-else description="暂无数据，请在配置面板绑定自助分析卡片" />
      </a-spin>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../../api/client';
import { buildMetricQueryPayload, type AdhocFilterItem } from '../../../utils/dataAppsStore';
import OlapChartPanel from '../../olap/OlapChartPanel.vue';
import OlapPivotTable, { type CellDrillthroughPayload } from '../../olap/OlapPivotTable.vue';
import {
  inferDefaultMetricFormat,
  type MetricFormatConfig,
  type OlapChartKind,
} from '../../olap/olapTypes';
import {
  buildPivotDataModelFromRows,
  type DashboardWidgetInstance,
  type WidgetDataState,
} from '../core/types';
import { useDashboardBus } from '../core/useDashboardBus';
import { useDashboardContainer } from '../core/useDashboardContainer';

interface DrillStep {
  dim: string;
  dimLabel: string;
  value: string;
  nextDim: string;
}

const DRILL_HIERARCHY = ['region_name', 'channel', 'pay_date', 'order_status', 'category_name'];

const props = defineProps<{
  widget: DashboardWidgetInstance;
  dataState: WidgetDataState;
}>();

const bus = useDashboardBus();
const container = useDashboardContainer();

const resolvedApp = computed(() => props.dataState.resolvedApp || null);
const baseRows = computed(() => props.dataState.rows || []);
const baseRowDims = computed(() => resolvedApp.value?.rowDims || []);
const baseColDims = computed(() => resolvedApp.value?.colDims || []);

const interactionMode = ref<'cross' | 'drill'>('cross');
const drillStack = ref<DrillStep[]>([]);
const drillRows = ref<any[] | null>(null);
const drillLoading = ref(false);

const currentDrillDim = computed(() =>
  drillStack.value.length ? drillStack.value[drillStack.value.length - 1].nextDim : ''
);

const effectiveRows = computed(() =>
  drillStack.value.length && drillRows.value !== null ? drillRows.value : baseRows.value
);

const effectiveRowDims = computed(() =>
  drillStack.value.length && currentDrillDim.value ? [currentDrillDim.value] : baseRowDims.value
);

const effectiveColDims = computed(() =>
  drillStack.value.length ? [] : baseColDims.value
);

const numericColumns = computed(() => {
  if (resolvedApp.value?.metrics?.length) return resolvedApp.value.metrics;
  const first = effectiveRows.value[0];
  if (!first) return [];
  return Object.keys(first).filter((k) => typeof first[k] === 'number');
});

const compactToolbar = computed(() => props.widget.props?.compactToolbar !== false);

function mapInitialChartKind(): OlapChartKind {
  const fromProps = props.widget.props?.chartKind as OlapChartKind | undefined;
  if (fromProps) return fromProps;
  const ct = resolvedApp.value?.chartType;
  if (ct === 'line' || ct === 'bar' || ct === 'donut' || ct === 'combo') return ct;
  return 'bar';
}

function mapInitialDisplayMode(): 'chart' | 'pivot' {
  if (props.widget.props?.displayMode === 'pivot') return 'pivot';
  if (props.widget.props?.displayMode === 'chart') return 'chart';
  return resolvedApp.value?.chartType === 'pivot' ? 'pivot' : 'chart';
}

const localDisplayMode = ref<'chart' | 'pivot'>(mapInitialDisplayMode());
const localChartKind = ref<OlapChartKind>(mapInitialChartKind());
const localActiveMetric = ref<string>(numericColumns.value[0] || '');

watch(
  () => [props.widget.props?.displayMode, props.widget.props?.chartKind, resolvedApp.value?.id],
  () => {
    localDisplayMode.value = mapInitialDisplayMode();
    localChartKind.value = mapInitialChartKind();
    drillStack.value = [];
    drillRows.value = null;
  }
);

// 当全局筛选或跨图联动刷新了底层数据时，若处于下钻态则自动重查当前下钻切片
watch(
  () => props.dataState.rows,
  () => {
    if (drillStack.value.length) {
      runDrillQuery();
    }
  }
);

watch(
  numericColumns,
  (cols) => {
    if (cols.length && !cols.includes(localActiveMetric.value)) {
      localActiveMetric.value = cols[0];
    }
  },
  { immediate: true }
);

const DIM_LABELS: Record<string, string> = {
  region_name: '大区',
  channel: '渠道',
  pay_date: '支付日期',
  order_status: '订单状态',
  category_name: '品类',
  city_name: '城市',
};

const METRIC_LABELS: Record<string, string> = {
  pay_amount: '支付金额',
  paid_order_cnt: '支付订单数',
  aov: '客单价',
  order_cnt: '下单数',
  refund_amount: '退款金额',
  gmv: '成交额',
};

const dimNameMap = computed(() => DIM_LABELS);
const metricNameMap = computed(() => METRIC_LABELS);

const metricFormats = computed<Record<string, MetricFormatConfig>>(() => {
  const out: Record<string, MetricFormatConfig> = {};
  const saved = resolvedApp.value?.metricFormats || {};
  for (const m of numericColumns.value) {
    out[m] = saved[m] || inferDefaultMetricFormat({ metric_code: m, metric_name: METRIC_LABELS[m] || m });
  }
  return out;
});

const pivotModel = computed(() =>
  buildPivotDataModelFromRows({
    rows: effectiveRows.value,
    rowDims: effectiveRowDims.value,
    colDims: effectiveColDims.value,
    metrics: numericColumns.value,
    dimNameMap: dimNameMap.value,
    metricNameMap: metricNameMap.value,
  })
);

const canPivot = computed(() => Boolean(pivotModel.value));

async function runDrillQuery() {
  const app = resolvedApp.value;
  if (!app || !drillStack.value.length) {
    drillRows.value = null;
    return;
  }
  const nextDim = currentDrillDim.value;
  const extraFilters: AdhocFilterItem[] = [];
  let startDate = app.startDate;
  let endDate = app.endDate;
  let dateRangePreset = app.dateRangePreset;

  const listenGlobal = props.widget.linkage?.listenGlobalFilters !== false;
  const listenCross = props.widget.linkage?.listenCrossFilter !== false;
  const ignoreDims = new Set(props.widget.linkage?.ignoreDims || []);

  if (bus && listenGlobal) {
    const gf = bus.globalFilters;
    if (gf.startDate && gf.endDate) {
      startDate = gf.startDate;
      endDate = gf.endDate;
      dateRangePreset = undefined;
    } else if (gf.datePreset) {
      dateRangePreset = gf.datePreset;
      startDate = '';
      endDate = '';
    }
    for (const [dim, vals] of Object.entries(gf.dims || {})) {
      if (!vals?.length || ignoreDims.has(dim)) continue;
      extraFilters.push({ dim, op: 'IN', value: vals.join(','), values: vals });
    }
  }

  if (bus && listenCross && bus.crossFilters.value.length) {
    for (const cf of bus.crossFilters.value) {
      if (cf.sourceWidgetId === props.widget.id || ignoreDims.has(cf.dim)) continue;
      extraFilters.push({ dim: cf.dim, op: 'EQ', value: cf.value, values: [cf.value] });
    }
  }

  for (const step of drillStack.value) {
    extraFilters.push({ dim: step.dim, op: 'EQ', value: step.value, values: [step.value] });
  }

  const payload = buildMetricQueryPayload({
    ...app,
    rowDims: [nextDim],
    colDims: [],
    startDate,
    endDate,
    dateRangePreset,
    filters: [...(app.filters || []), ...extraFilters],
  });

  drillLoading.value = true;
  try {
    const role = container?.viewerRole.value || 'admin';
    const res = await dmpApi.queryMetrics(payload, {
      'X-User-Id': `dash_${role}`,
      'X-User-Role': encodeURIComponent(role),
    });
    drillRows.value = res.rows || [];
    if (localDisplayMode.value === 'pivot') {
      localDisplayMode.value = 'chart';
    }
  } catch (e: any) {
    Message.error(e?.message || '下钻查询失败');
  } finally {
    drillLoading.value = false;
  }
}

function drillUp() {
  if (!drillStack.value.length) return;
  drillStack.value = drillStack.value.slice(0, -1);
  if (drillStack.value.length) {
    runDrillQuery();
  } else {
    drillRows.value = null;
  }
}

function resetDrill() {
  drillStack.value = [];
  drillRows.value = null;
}

function openSliceDrillthrough() {
  const app = resolvedApp.value;
  if (!app || !container) return;
  container.openDrillthrough({
    title: `${props.widget.title}（下钻切片）`,
    modelCode: app.modelCode,
    startDate: app.startDate,
    endDate: app.endDate,
    dateRangePreset: app.dateRangePreset,
    extraPredicates: drillStack.value.map((s) => ({
      dim: s.dim,
      label: s.dimLabel,
      value: s.value,
    })),
  });
}

function onPivotCellDrillthrough(payload: CellDrillthroughPayload) {
  const app = resolvedApp.value;
  if (!app || !container) return;
  const predicates: Array<{ dim: string; label?: string; value: string }> = drillStack.value.map(
    (s) => ({ dim: s.dim, label: s.dimLabel, value: s.value })
  );
  payload.rowDimCodes.forEach((dim, idx) => {
    const val = payload.rowValues[idx];
    if (dim && val !== undefined && val !== '空') {
      predicates.push({ dim, label: dimNameMap.value[dim] || dim, value: String(val) });
    }
  });
  payload.colDimCodes.forEach((dim, idx) => {
    const val = payload.colValues[idx];
    if (dim && val !== undefined && val !== '空') {
      predicates.push({ dim, label: dimNameMap.value[dim] || dim, value: String(val) });
    }
  });
  container.openDrillthrough({
    title: props.widget.title,
    modelCode: app.modelCode,
    startDate: app.startDate,
    endDate: app.endDate,
    dateRangePreset: app.dateRangePreset,
    extraPredicates: predicates,
  });
}

function onChartElementClick(primaryVal: string) {
  if (!primaryVal) return;
  const dims = Array.from(new Set([...effectiveRowDims.value, ...effectiveColDims.value]));
  const targetDim =
    localDisplayMode.value === 'pivot'
      ? effectiveRowDims.value[0] || dims[0]
      : dims.find((d) => d.includes('date') || d.includes('time')) || dims[0];
  if (!targetDim) return;
  // 若组合标签带 " / " 或 " · "，取首维度值
  const cleanVal = String(primaryVal).split(' / ')[0].split(' · ')[0].trim();
  if (!cleanVal) return;
  const dimLabel = dimNameMap.value[targetDim] || targetDim;

  // 模式 A：卡片内维度下钻
  if (interactionMode.value === 'drill') {
    const usedDims = new Set<string>([targetDim, ...drillStack.value.map((s) => s.dim)]);
    const nextDim = DRILL_HIERARCHY.find((d) => !usedDims.has(d));
    if (!nextDim) {
      // 已达最末层级，直接穿透明细
      if (resolvedApp.value && container) {
        container.openDrillthrough({
          title: `${props.widget.title}（${dimLabel}=${cleanVal}）`,
          modelCode: resolvedApp.value.modelCode,
          startDate: resolvedApp.value.startDate,
          endDate: resolvedApp.value.endDate,
          dateRangePreset: resolvedApp.value.dateRangePreset,
          extraPredicates: [
            ...drillStack.value.map((s) => ({ dim: s.dim, label: s.dimLabel, value: s.value })),
            { dim: targetDim, label: dimLabel, value: cleanVal },
          ],
        });
      }
      return;
    }
    drillStack.value = [...drillStack.value, { dim: targetDim, dimLabel, value: cleanVal, nextDim }];
    runDrillQuery();
    return;
  }

  // 模式 B：多条件叠加跨图联动
  if (!bus) return;
  const isTogglingOff = bus.crossFilters.value.some(
    (c) => c.sourceWidgetId === props.widget.id && c.dim === targetDim && c.value === cleanVal
  );
  bus.toggleCrossFilter({
    sourceWidgetId: props.widget.id,
    sourceTitle: props.widget.title,
    dim: targetDim,
    dimLabel,
    value: cleanVal,
  });
  if (isTogglingOff) {
    Message.info(`已移除联动：${dimLabel} = ${cleanVal}`);
  } else {
    const count = bus.crossFilters.value.length;
    Message.success(
      count > 1
        ? `已叠加联动：${dimLabel} = ${cleanVal}（共 ${count} 项条件）`
        : `跨图联动：${dimLabel} = ${cleanVal}`
    );
  }
}
</script>

<style scoped>
.adhoc-embed-widget {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  gap: 6px;
}
.embed-subbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  flex-shrink: 0;
}
.embed-model-tag {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.drill-breadcrumb {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 4px 8px;
  border-radius: 6px;
  background: rgba(22, 93, 255, 0.08);
  border: 1px solid rgba(22, 93, 255, 0.22);
  font-size: 11.5px;
  flex-shrink: 0;
  flex-wrap: wrap;
}
.drill-crumbs {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
  color: var(--dmp-text, #1d2129);
}
.drill-badge {
  padding: 0 5px;
  border-radius: 3px;
  background: #165dff;
  color: #fff;
  font-size: 10.5px;
  font-weight: 600;
  line-height: 17px;
}
.drill-crumb-item {
  font-weight: 600;
  color: #165dff;
}
.drill-sep {
  color: var(--dmp-text-secondary, #86909c);
  margin-right: 3px;
}
.drill-cur-dim {
  color: var(--dmp-text-secondary, #4e5969);
}
.embed-stage {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.embed-spin {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
}
.embed-spin :deep(.arco-spin-children) {
  flex: 1;
  min-height: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
}
.embed-stage :deep(.olap-chart-panel) {
  flex: 1;
  min-height: 0;
  height: 100%;
}
.embed-stage :deep(.echarts-canvas) {
  flex: 1;
  height: 100% !important;
  min-height: 180px;
}
.is-compact .embed-stage :deep(.chart-toolbar),
.is-compact .embed-stage :deep(.chart-hint),
.is-compact .embed-stage :deep(.pivot-toolbar) {
  display: none;
}
.embed-stage :deep(.pivot-wrap) {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}
.embed-stage :deep(.pivot-table-scroll) {
  flex: 1;
  min-height: 0;
}
</style>
