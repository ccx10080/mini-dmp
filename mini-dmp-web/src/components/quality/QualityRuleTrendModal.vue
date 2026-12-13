<template>
  <a-modal
    :visible="visible"
    :title="trendData ? `指标波动趋势：${trendData.ruleCode}` : '指标波动趋势'"
    :width="760"
    :footer="false"
    @cancel="emit('update:visible', false)"
  >
    <a-spin :loading="loading" style="width: 100%">
      <div v-if="trendData" class="qrt-wrap">
        <div class="qrt-meta">
          <a-space wrap size="medium">
            <span>规则名称：<b>{{ trendData.ruleName || trendData.ruleCode }}</b></span>
            <span>判定模式：<a-tag size="small" color="arcoblue">{{ trendData.thresholdMode }}</a-tag></span>
            <span>阈值：<code>{{ trendData.thresholdExpr }}</code></span>
            <span>历史样本：<b>{{ trendData.pointCount }}</b> 次</span>
          </a-space>
        </div>

        <div v-if="trendData.points?.length" ref="chartRef" class="qrt-chart" />
        <a-empty v-else description="该规则暂无历史执行记录" />
      </div>
    </a-spin>
  </a-modal>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue';
import * as echarts from 'echarts';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const props = defineProps<{
  visible: boolean;
  ruleId: number | null;
}>();

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void;
}>();

const loading = ref(false);
const trendData = ref<any>(null);
const chartRef = ref<HTMLElement | null>(null);
let chart: echarts.ECharts | null = null;

function renderChart() {
  if (!chartRef.value || !trendData.value?.points?.length) return;
  if (!chart) chart = echarts.init(chartRef.value);
  const pts = trendData.value.points;
  const hasBaseline = pts.some((p: any) => p.baselineValue != null);

  const series: any[] = [
    {
      name: '实际值',
      type: 'line',
      smooth: true,
      symbolSize: 8,
      itemStyle: {
        color: (params: any) => {
          const st = pts[params.dataIndex]?.status;
          return st === 'PASSED' ? '#00b42a' : '#f53f3f';
        },
      },
      lineStyle: { color: '#165dff', width: 2 },
      data: pts.map((p: any) => p.actualValue),
    },
  ];
  if (hasBaseline) {
    series.push({
      name: '动态基线',
      type: 'line',
      smooth: true,
      symbol: 'none',
      lineStyle: { color: '#ff7d00', width: 2, type: 'dashed' },
      data: pts.map((p: any) => p.baselineValue),
    });
  }

  chart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { data: hasBaseline ? ['实际值', '动态基线'] : ['实际值'], bottom: 0 },
    grid: { top: 20, left: 48, right: 24, bottom: 38 },
    xAxis: {
      type: 'category',
      data: pts.map((p: any) => p.bizDate || p.executedAt),
      axisLabel: { fontSize: 11 },
    },
    yAxis: { type: 'value' },
    series,
  });
}

watch(
  () => [props.visible, props.ruleId] as const,
  async ([open, id]) => {
    if (!open || !id) return;
    loading.value = true;
    trendData.value = null;
    try {
      trendData.value = await dmpApi.getDqcRuleTrend(id, 30);
      await nextTick();
      renderChart();
    } catch (e: any) {
      Message.error(e.message || '加载规则历史趋势失败');
    } finally {
      loading.value = false;
    }
  }
);

onBeforeUnmount(() => {
  chart?.dispose();
});
</script>

<style scoped>
.qrt-meta {
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
  font-size: 12px;
  margin-bottom: 12px;
}
.qrt-chart {
  width: 100%;
  height: 280px;
}
</style>
