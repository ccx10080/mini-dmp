<template>
  <div class="qd-wrap">
    <div class="qd-head">
      <a-space size="small">
        <span class="qd-title">DAMA 6 维度质量驾驶舱</span>
        <span v-if="dashboard?.evaluatedAt" class="qd-muted">更新于 {{ dashboard.evaluatedAt }}</span>
      </a-space>
      <a-space size="small">
        <a-radio-group v-model="days" type="button" size="small" @change="loadDashboard">
          <a-radio :value="7">近 7 天</a-radio>
          <a-radio :value="30">近 30 天</a-radio>
          <a-radio :value="90">近 90 天</a-radio>
        </a-radio-group>
        <a-button size="small" :loading="loading" @click="loadDashboard">刷新</a-button>
      </a-space>
    </div>

    <!-- 顶部 4 个核心评分 KPI 卡 -->
    <div class="qd-kpi-grid" v-if="summary">
      <div class="qd-kpi-card">
        <div class="qd-kpi-label">综合质量健康分</div>
        <div class="qd-kpi-val" :style="{ color: scoreColor(summary.overallScore) }">
          {{ summary.overallScore }}
          <a-tag size="small" :color="gradeColor(summary.healthGrade)" style="margin-left: 6px; vertical-align: middle">
            {{ summary.healthGrade }}
          </a-tag>
        </div>
        <div class="qd-muted">基于 DAMA 6 维度加权（BLOCK 1.5x 扣分）</div>
      </div>
      <div class="qd-kpi-card">
        <div class="qd-kpi-label">资产表 DQC 覆盖率</div>
        <div class="qd-kpi-val">{{ summary.coverageRate }}%</div>
        <div class="qd-muted">已覆盖 {{ summary.coveredTables }} / {{ summary.totalTables }} 张表（启用 {{ summary.enabledRules }} 条规则）</div>
      </div>
      <div class="qd-kpi-card">
        <div class="qd-kpi-label">近 {{ summary.days }} 天校验通过率</div>
        <div class="qd-kpi-val" :style="{ color: scoreColor(summary.overallPassRate) }">{{ summary.overallPassRate }}%</div>
        <div class="qd-muted">总执行 {{ summary.totalRuns }} 次 · 通过 {{ summary.passedRuns }} 次</div>
      </div>
      <div class="qd-kpi-card">
        <div class="qd-kpi-label">异常与强阻断次数</div>
        <div class="qd-kpi-val" :style="{ color: (summary.failedRuns + summary.blockedRuns) > 0 ? '#f53f3f' : '#00b42a' }">
          {{ summary.failedRuns + summary.blockedRuns }}
        </div>
        <div class="qd-muted">BLOCK 阻断 {{ summary.blockedRuns }} 次 · WARN 告警 {{ summary.failedRuns }} 次</div>
      </div>
    </div>

    <!-- 中间双图：6 维度雷达图 + 近 N 天趋势图 -->
    <div class="qd-chart-grid">
      <div class="qd-chart-card">
        <div class="qd-card-title">DAMA 6 维度质量评分雷达</div>
        <div ref="radarRef" class="qd-chart-box" />
        <div class="qd-dim-pills" v-if="dimensions.length">
          <div v-for="d in dimensions" :key="d.dimension" class="qd-dim-pill">
            <span>{{ d.label }}</span>
            <b :style="{ color: scoreColor(d.score) }">{{ d.score }}</b>
            <span class="qd-muted">({{ d.ruleCount }}规)</span>
          </div>
        </div>
      </div>

      <div class="qd-chart-card">
        <div class="qd-card-title">近 {{ days }} 天校验通过率与异常趋势</div>
        <div ref="trendRef" class="qd-chart-box" />
      </div>
    </div>

    <!-- 底部双表：分层覆盖率 + 低分风险表排行 -->
    <div class="qd-bottom-grid">
      <div class="qd-table-card">
        <div class="qd-card-title">数仓分层 DQC 覆盖率与健康度</div>
        <a-table
          :data="byLayer"
          :pagination="false"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
        >
          <template #columns>
            <a-table-column title="数仓分层" data-index="layer" :width="90">
              <template #cell="{ record }">
                <a-tag size="small" color="arcoblue">{{ record.layer }}</a-tag>
              </template>
            </a-table-column>
            <a-table-column title="覆盖率" :width="150">
              <template #cell="{ record }">
                <a-progress :percent="Number(((record.coverageRate || 0) / 100).toFixed(2))" size="small" />
                <div class="qd-muted">{{ record.coveredTables }}/{{ record.totalTables }} 表 ({{ record.ruleCount }} 规)</div>
              </template>
            </a-table-column>
            <a-table-column title="通过率" :width="85">
              <template #cell="{ record }">{{ record.passRate }}%</template>
            </a-table-column>
            <a-table-column title="质量分" :width="80">
              <template #cell="{ record }">
                <b :style="{ color: scoreColor(record.score) }">{{ record.score }}</b>
              </template>
            </a-table-column>
          </template>
        </a-table>
      </div>

      <div class="qd-table-card">
        <div class="qd-card-title">低分风险资产表排行（点击下钻规则与日志）</div>
        <a-table
          :data="tableRankings.slice(0, 10)"
          :pagination="false"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
        >
          <template #columns>
            <a-table-column title="资产表" :width="210">
              <template #cell="{ record }">
                <a-link @click="emit('drill-table', record.tableId)" class="qd-mono">
                  [{{ record.layer }}] {{ record.fullTable }}
                </a-link>
              </template>
            </a-table-column>
            <a-table-column title="规则数" data-index="ruleCount" :width="75" />
            <a-table-column title="失败/阻断" :width="90">
              <template #cell="{ record }">
                <span :style="{ color: record.failedCount > 0 ? '#f53f3f' : '#00b42a', fontWeight: 600 }">
                  {{ record.failedCount }}
                </span>
                <span v-if="record.blockedCount > 0" class="qd-muted"> (阻{{ record.blockedCount }})</span>
              </template>
            </a-table-column>
            <a-table-column title="质量分" :width="80">
              <template #cell="{ record }">
                <b :style="{ color: scoreColor(record.score) }">{{ record.score }}</b>
              </template>
            </a-table-column>
          </template>
        </a-table>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import * as echarts from 'echarts';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const emit = defineEmits<{
  (e: 'drill-table', tableId: number): void;
}>();

const loading = ref(false);
const days = ref(30);
const dashboard = ref<any>(null);

const radarRef = ref<HTMLElement | null>(null);
const trendRef = ref<HTMLElement | null>(null);
let radarChart: echarts.ECharts | null = null;
let trendChart: echarts.ECharts | null = null;

const summary = computed(() => dashboard.value?.summary || null);
const dimensions = computed(() => dashboard.value?.dimensions || []);
const byLayer = computed(() => dashboard.value?.byLayer || []);
const dailyTrend = computed(() => dashboard.value?.dailyTrend || []);
const tableRankings = computed(() => dashboard.value?.tableRankings || []);

function scoreColor(score: number) {
  if (score >= 90) return '#00b42a';
  if (score >= 75) return '#ff7d00';
  return '#f53f3f';
}

function gradeColor(grade: string) {
  if (grade === 'EXCELLENT') return 'green';
  if (grade === 'GOOD') return 'arcoblue';
  if (grade === 'WARNING') return 'orange';
  return 'red';
}

function renderCharts() {
  if (radarRef.value) {
    if (!radarChart) radarChart = echarts.init(radarRef.value);
    const dims = dimensions.value;
    radarChart.setOption({
      tooltip: { trigger: 'item' },
      radar: {
        radius: '66%',
        indicator: dims.map((d: any) => ({ name: d.label, max: 100 })),
      },
      series: [
        {
          name: 'DAMA 6 维度质量分',
          type: 'radar',
          areaStyle: { color: 'rgba(22, 93, 255, 0.16)' },
          lineStyle: { color: '#165dff', width: 2 },
          itemStyle: { color: '#165dff' },
          data: [{ value: dims.map((d: any) => d.score), name: '质量评分' }],
        },
      ],
    });
  }

  if (trendRef.value) {
    if (!trendChart) trendChart = echarts.init(trendRef.value);
    const pts = dailyTrend.value;
    trendChart.setOption({
      tooltip: { trigger: 'axis' },
      legend: { data: ['通过率(%)', '异常次数', '总校验数'], bottom: 0 },
      grid: { top: 20, left: 44, right: 44, bottom: 38 },
      xAxis: {
        type: 'category',
        data: pts.map((p: any) => p.date),
        axisLabel: { fontSize: 11 },
      },
      yAxis: [
        { type: 'value', name: '通过率%', min: 0, max: 100 },
        { type: 'value', name: '次数', minInterval: 1 },
      ],
      series: [
        {
          name: '总校验数',
          type: 'bar',
          yAxisIndex: 1,
          barMaxWidth: 18,
          itemStyle: { color: 'rgba(22, 93, 255, 0.22)' },
          data: pts.map((p: any) => p.totalRuns),
        },
        {
          name: '异常次数',
          type: 'bar',
          yAxisIndex: 1,
          barMaxWidth: 18,
          itemStyle: { color: '#f53f3f' },
          data: pts.map((p: any) => (p.failedRuns || 0) + (p.blockedRuns || 0)),
        },
        {
          name: '通过率(%)',
          type: 'line',
          smooth: true,
          itemStyle: { color: '#00b42a' },
          data: pts.map((p: any) => p.passRate),
        },
      ],
    });
  }
}

async function loadDashboard() {
  loading.value = true;
  try {
    dashboard.value = await dmpApi.getDqcDashboard(days.value);
    await nextTick();
    renderCharts();
  } catch (e: any) {
    Message.error(e.message || '加载质量驾驶舱失败');
  } finally {
    loading.value = false;
  }
}

function handleResize() {
  radarChart?.resize();
  trendChart?.resize();
}

onMounted(() => {
  loadDashboard();
  window.addEventListener('resize', handleResize);
});

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize);
  radarChart?.dispose();
  trendChart?.dispose();
});

defineExpose({ refresh: loadDashboard });
</script>

<style scoped>
.qd-wrap {
  margin-top: 8px;
}
.qd-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
.qd-title {
  font-size: 14px;
  font-weight: 600;
}
.qd-muted {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.qd-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.qd-kpi-card {
  padding: 12px 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
}
.qd-kpi-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.qd-kpi-val {
  font-size: 22px;
  font-weight: 700;
  margin: 4px 0 2px;
}
.qd-chart-grid {
  display: grid;
  grid-template-columns: 1fr 1.45fr;
  gap: 12px;
  margin-bottom: 14px;
}
.qd-chart-card,
.qd-table-card {
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
}
.qd-card-title {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 8px;
}
.qd-chart-box {
  width: 100%;
  height: 230px;
}
.qd-dim-pills {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 6px;
  margin-top: 6px;
}
.qd-dim-pill {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 8px;
  border-radius: 6px;
  border: 1px solid var(--dmp-border);
  font-size: 11px;
}
.qd-bottom-grid {
  display: grid;
  grid-template-columns: 1fr 1.25fr;
  gap: 12px;
}
.qd-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
</style>
