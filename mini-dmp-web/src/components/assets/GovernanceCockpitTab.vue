<template>
  <div>
    <!-- 顶部 6 大治理健康 KPI 卡片 -->
    <div class="cockpit-kpi-grid">
      <div class="cockpit-kpi-card">
        <div class="ck-label">全域治理健康分</div>
        <div
          class="ck-val"
          :style="{ color: cockpitKpis.healthScore >= 80 ? '#00b42a' : cockpitKpis.healthScore >= 60 ? '#ff7d00' : '#f53f3f' }"
        >
          {{ cockpitKpis.healthScore }} <span class="ck-unit">/ 100</span>
        </div>
        <div class="ck-sub">共纳管 {{ cockpitKpis.totalAssets }} 项全域资产</div>
      </div>
      <div class="cockpit-kpi-card">
        <div class="ck-label">官方 / 校验认证率</div>
        <div class="ck-val">{{ cockpitKpis.certifiedRate }}<span class="ck-unit">%</span></div>
        <div class="ck-sub">已认证 {{ cockpitKpis.certifiedCount }} / {{ cockpitKpis.totalAssets }}</div>
      </div>
      <div class="cockpit-kpi-card">
        <div class="ck-label">业务描述完整率</div>
        <div class="ck-val">{{ cockpitKpis.documentedRate }}<span class="ck-unit">%</span></div>
        <div class="ck-sub">标签/术语覆盖 {{ cockpitKpis.taggedRate }}%</div>
      </div>
      <div class="cockpit-kpi-card">
        <div class="ck-label">物理表 DQC 覆盖率</div>
        <div class="ck-val">{{ cockpitKpis.dqcCoverageRate }}<span class="ck-unit">%</span></div>
        <div class="ck-sub">已配置 {{ cockpitKpis.dqcCoveredTables }} / {{ cockpitKpis.totalTables }} 张表</div>
      </div>
      <div class="cockpit-kpi-card">
        <div class="ck-label">热 / 温活跃资产</div>
        <div class="ck-val" style="color: #165dff">
          {{ cockpitKpis.hotCount + cockpitKpis.warmCount }}
          <span class="ck-unit">项</span>
        </div>
        <div class="ck-sub">🔥 热 {{ cockpitKpis.hotCount }} · 🌤 温 {{ cockpitKpis.warmCount }}</div>
      </div>
      <div class="cockpit-kpi-card">
        <div class="ck-label">冷 / 僵尸待治理资产</div>
        <div class="ck-val" :style="{ color: cockpitKpis.zombieCount > 0 ? '#f53f3f' : '#ff7d00' }">
          {{ cockpitKpis.coldCount + cockpitKpis.zombieCount }}
          <span class="ck-unit">项</span>
        </div>
        <div class="ck-sub">
          💀 僵尸 {{ cockpitKpis.zombieCount }} · ❄️ 冷 {{ cockpitKpis.coldCount }} · 📦 已归档 {{ cockpitKpis.archivedCount }}
        </div>
      </div>
    </div>

    <!-- 双图可视化：冷热生命周期分布环形图 + 6 类资产治理健康度对比柱图 -->
    <div class="cockpit-charts-grid">
      <div class="dmp-card cockpit-chart-card">
        <div class="cockpit-section-head">
          <span class="cockpit-section-title">冷热生命周期分层分布</span>
          <span class="unified-asset-sub">最近巡检：{{ cockpitInspectedAt || '-' }}</span>
        </div>
        <div ref="cockpitLifecycleChartEl" class="cockpit-chart-box" />
      </div>
      <div class="dmp-card cockpit-chart-card">
        <div class="cockpit-section-head">
          <span class="cockpit-section-title">各类资产治理健康度对比</span>
          <span class="unified-asset-sub">总量 / 已认证 / 平均健康分</span>
        </div>
        <div ref="cockpitTypeChartEl" class="cockpit-chart-box" />
      </div>
    </div>

    <!-- 治理缺陷快速诊断条 -->
    <div v-if="cockpitIssueSummary.length" class="cockpit-issue-strip">
      <span class="hot-assets-title">🩺 治理缺陷诊断：</span>
      <button
        v-for="iss in cockpitIssueSummary"
        :key="iss.issueType"
        type="button"
        class="cockpit-issue-chip"
        :class="{ active: cockpitFilters.issueType === iss.issueType }"
        @click="toggleCockpitIssueFilter(iss.issueType)"
      >
        <span>{{ iss.label }}</span>
        <a-tag :color="iss.count > 0 ? 'orangered' : 'gray'" size="small">{{ iss.count }}</a-tag>
      </button>
    </div>

    <!-- 冷热生命周期巡检与一键处置表 -->
    <div class="dmp-card" style="margin-bottom: 14px">
      <div class="unified-facet-bar">
        <a-space wrap size="small">
          <a-radio-group
            v-model="cockpitFilters.tier"
            type="button"
            size="small"
            @change="runCockpitInspection"
          >
            <a-radio value="ALL">全部</a-radio>
            <a-radio value="ZOMBIE">💀 僵尸</a-radio>
            <a-radio value="COLD">❄️ 冷资产</a-radio>
            <a-radio value="WARM">🌤 温资产</a-radio>
            <a-radio value="HOT">🔥 热资产</a-radio>
            <a-radio value="ARCHIVED">📦 已归档</a-radio>
          </a-radio-group>
          <a-select
            v-model="cockpitFilters.domain"
            size="small"
            allow-clear
            placeholder="全部业务域"
            style="width: 130px"
            @change="runCockpitInspection"
          >
            <a-option v-for="d in cockpitDomains" :key="d.domain" :value="d.domain">
              {{ d.domain }} ({{ d.total }})
            </a-option>
          </a-select>
          <a-button size="small" @click="resetCockpitFilters">重置筛选</a-button>
        </a-space>
        <a-space size="small">
          <a-button type="primary" size="small" :loading="cockpitLoading" @click="runCockpitInspection">
            一键冷热与健康度巡检
          </a-button>
        </a-space>
      </div>

      <a-table
        :data="cockpitInspectionItems"
        :loading="cockpitLoading"
        :pagination="{ pageSize: 10 }"
        size="small"
        row-key="urn"
        :scroll="{ x: 1220 }"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="资产名称与类型" :width="230">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-tag :color="assetTypeColor(record.assetType)" size="small" bordered>
                  {{ record.assetTypeLabel }}
                </a-tag>
                <span class="table-link" @click="emit('open-asset', record)">{{ record.name }}</span>
              </a-space>
              <div class="unified-asset-sub">{{ record.domain }} · 责任人 {{ record.owner || '-' }}</div>
            </template>
          </a-table-column>
          <a-table-column title="冷热分层" :width="105">
            <template #cell="{ record }">
              <a-tag :color="lifecycleTierColor(record.lifecycleTier)" size="small">
                {{ lifecycleTierLabel(record.lifecycleTier) }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="治理健康分" :width="125">
            <template #cell="{ record }">
              <div class="gov-score-cell">
                <div class="gov-bar-track">
                  <div
                    class="gov-bar-fill"
                    :style="{
                      width: `${record.govScore}%`,
                      background: record.govScore >= 80 ? '#00b42a' : record.govScore >= 50 ? '#ff7d00' : '#f53f3f',
                    }"
                  />
                </div>
                <span class="gov-score-txt">{{ record.govScore }}</span>
              </div>
            </template>
          </a-table-column>
          <a-table-column title="热度 / 闲置" :width="130">
            <template #cell="{ record }">
              <div style="font-size: 12px; font-weight: 600; font-variant-numeric: tabular-nums">
                🔥 {{ record.heatScore ?? 0 }} · 👁 {{ record.viewCount ?? 0 }}
              </div>
              <div class="unified-asset-sub">
                闲置 {{ record.inactiveDays ?? 0 }} 天{{ record.ttlDays ? ` · TTL ${record.ttlDays}天` : '' }}
              </div>
            </template>
          </a-table-column>
          <a-table-column title="诊断缺陷" :width="215">
            <template #cell="{ record }">
              <a-space v-if="record.issues?.length" wrap :size="4">
                <a-tag v-for="iss in record.issues" :key="iss" size="small" color="orangered" bordered>
                  {{ cockpitIssueLabel(iss) }}
                </a-tag>
              </a-space>
              <a-tag v-else size="small" color="green" bordered>健康无缺陷</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="治理建议" data-index="suggestion" :width="210" ellipsis tooltip />
          <a-table-column title="生命周期处置" :width="230" fixed="right">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button
                  v-if="record.lifecycleTier !== 'ARCHIVED'"
                  size="mini"
                  status="warning"
                  @click="openLifecycleModal(record, 'MARK_DEPRECATED')"
                >
                  待下线
                </a-button>
                <a-button
                  v-if="record.lifecycleTier !== 'ARCHIVED'"
                  size="mini"
                  status="danger"
                  @click="openLifecycleModal(record, 'ARCHIVE')"
                >
                  归档
                </a-button>
                <a-button
                  v-if="record.lifecycleTier === 'ARCHIVED' || record.lifecycleTier === 'ZOMBIE'"
                  size="mini"
                  type="outline"
                  status="success"
                  @click="openLifecycleModal(record, 'KEEP_ACTIVE')"
                >
                  激活
                </a-button>
                <a-button size="mini" @click="openLifecycleModal(record, 'SET_TTL')">设TTL</a-button>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 生命周期处置审计日志 -->
    <div class="dmp-card">
      <div class="cockpit-section-head" style="margin-bottom: 10px">
        <span class="cockpit-section-title">生命周期处置审计记录 ({{ cockpitRecentActions.length }})</span>
        <span class="unified-asset-sub">追踪归档清理、待下线标记、TTL 策略与恢复操作</span>
      </div>
      <a-table
        :data="cockpitRecentActions"
        :pagination="{ pageSize: 6 }"
        size="small"
        row-key="actionId"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="处置动作" :width="115">
            <template #cell="{ record }">
              <a-tag :color="lifecycleActionColor(record.actionType)" size="small">
                {{ lifecycleActionLabel(record.actionType) }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="资产名称" :width="200">
            <template #cell="{ record }">
              <span style="font-weight: 600">{{ record.assetName }}</span>
              <div class="unified-urn">{{ record.assetUrn }}</div>
            </template>
          </a-table-column>
          <a-table-column title="TTL" :width="82">
            <template #cell="{ record }">{{ record.ttlDays ? `${record.ttlDays} 天` : '-' }}</template>
          </a-table-column>
          <a-table-column title="操作人" data-index="operator" :width="105" />
          <a-table-column title="处置说明" data-index="reason" ellipsis tooltip />
          <a-table-column title="时间" :width="160">
            <template #cell="{ record }">{{ formatTime(record.createdAt) }}</template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 生命周期处置弹窗 -->
    <a-modal
      v-model:visible="lifecycleModalVisible"
      :title="`生命周期处置 · ${lifecycleDraft.assetName}`"
      :ok-loading="lifecycleSaving"
      @ok="submitLifecycleAction"
    >
      <a-form :model="lifecycleDraft" layout="vertical" size="small">
        <a-form-item label="资产 URN">
          <span class="unified-urn">{{ lifecycleDraft.assetUrn }}</span>
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="处置动作">
              <a-select v-model="lifecycleDraft.actionType">
                <a-option value="MARK_DEPRECATED">标记待下线 (DEPRECATED)</a-option>
                <a-option value="ARCHIVE">归档清理 (ARCHIVE)</a-option>
                <a-option value="SET_TTL">设置保留期 (SET_TTL)</a-option>
                <a-option value="KEEP_ACTIVE">保留并激活 (KEEP_ACTIVE)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item v-if="lifecycleDraft.actionType === 'SET_TTL'" label="TTL 保留天数">
              <a-select v-model="lifecycleDraft.ttlDays">
                <a-option :value="30">30 天</a-option>
                <a-option :value="90">90 天</a-option>
                <a-option :value="180">180 天</a-option>
                <a-option :value="365">365 天</a-option>
              </a-select>
            </a-form-item>
            <a-form-item v-else label="操作人">
              <a-input v-model="lifecycleDraft.operator" placeholder="admin" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="处置理由 / 治理备注">
          <a-textarea
            v-model="lifecycleDraft.reason"
            :auto-size="{ minRows: 2, maxRows: 4 }"
            placeholder="说明下线原因、替代资产或保留周期依据..."
          />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import * as echarts from 'echarts';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';
import {
  assetTypeColor,
  cockpitIssueLabel,
  formatTime,
  lifecycleActionColor,
  lifecycleActionLabel,
  lifecycleTierColor,
  lifecycleTierLabel,
} from '../../composables/useAssetCatalogMeta';

const props = defineProps<{
  isActive: boolean;
}>();

const emit = defineEmits<{
  (e: 'open-asset', item: any): void;
  (e: 'refresh-all'): void;
  (e: 'overview-loaded', payload: { zombieCount: number; govScoreMap: Record<string, number> }): void;
}>();

const cockpitLoading = ref(false);
const cockpitInspectedAt = ref('');
const cockpitKpis = ref({
  totalAssets: 0,
  healthScore: 0,
  certifiedCount: 0,
  certifiedRate: 0,
  documentedCount: 0,
  documentedRate: 0,
  taggedCount: 0,
  taggedRate: 0,
  totalTables: 0,
  dqcCoveredTables: 0,
  dqcCoverageRate: 0,
  hotCount: 0,
  warmCount: 0,
  coldCount: 0,
  zombieCount: 0,
  archivedCount: 0,
  issueAssetCount: 0,
  totalStorageBytes: 0,
});
const cockpitByAssetType = ref<any[]>([]);
const cockpitDomains = ref<any[]>([]);
const cockpitLifecycleDist = ref<Array<{ tier: string; label: string; count: number }>>([]);
const cockpitIssueSummary = ref<Array<{ issueType: string; label: string; count: number }>>([]);
const cockpitInspectionItems = ref<any[]>([]);
const cockpitRecentActions = ref<any[]>([]);
const cockpitFilters = reactive({
  tier: 'ALL',
  issueType: '' as string,
  domain: undefined as string | undefined,
});

const cockpitLifecycleChartEl = ref<HTMLElement | null>(null);
const cockpitTypeChartEl = ref<HTMLElement | null>(null);
let lifecycleChartInst: echarts.ECharts | null = null;
let typeChartInst: echarts.ECharts | null = null;

const lifecycleModalVisible = ref(false);
const lifecycleSaving = ref(false);
const lifecycleDraft = reactive({
  assetUrn: '',
  assetName: '',
  assetType: 'TABLE',
  actionType: 'MARK_DEPRECATED' as 'MARK_DEPRECATED' | 'ARCHIVE' | 'SET_TTL' | 'KEEP_ACTIVE',
  ttlDays: 90,
  operator: 'admin',
  reason: '',
});

function renderCockpitCharts() {
  if (!props.isActive) return;
  nextTick(() => {
    if (cockpitLifecycleChartEl.value) {
      if (!lifecycleChartInst) lifecycleChartInst = echarts.init(cockpitLifecycleChartEl.value);
      const colorMap: Record<string, string> = {
        HOT: '#f77234',
        WARM: '#165dff',
        COLD: '#14c9c9',
        ZOMBIE: '#f53f3f',
        ARCHIVED: '#86909c',
      };
      lifecycleChartInst.setOption({
        tooltip: { trigger: 'item', formatter: '{b}: {c} ({d}%)' },
        legend: { bottom: 0, textStyle: { fontSize: 11 } },
        series: [
          {
            name: '冷热分层',
            type: 'pie',
            radius: ['44%', '72%'],
            center: ['50%', '44%'],
            itemStyle: { borderRadius: 5, borderWidth: 1 },
            label: { formatter: '{b}: {c}', fontSize: 11 },
            data: cockpitLifecycleDist.value.map((d) => ({
              name: d.label,
              value: d.count,
              itemStyle: { color: colorMap[d.tier] || '#86909c' },
            })),
          },
        ],
      });
      lifecycleChartInst.resize();
    }
    if (cockpitTypeChartEl.value) {
      if (!typeChartInst) typeChartInst = echarts.init(cockpitTypeChartEl.value);
      const labels = cockpitByAssetType.value.map((r) => r.label);
      typeChartInst.setOption({
        tooltip: { trigger: 'axis' },
        legend: { bottom: 0, textStyle: { fontSize: 11 } },
        grid: { top: 20, left: 36, right: 36, bottom: 38 },
        xAxis: { type: 'category', data: labels, axisLabel: { fontSize: 11 } },
        yAxis: [
          { type: 'value', name: '数量', minInterval: 1 },
          { type: 'value', name: '健康分', min: 0, max: 100 },
        ],
        series: [
          {
            name: '资产总数',
            type: 'bar',
            barMaxWidth: 20,
            data: cockpitByAssetType.value.map((r) => r.total),
            itemStyle: { color: '#165dff', borderRadius: [3, 3, 0, 0] },
          },
          {
            name: '已认证',
            type: 'bar',
            barMaxWidth: 20,
            data: cockpitByAssetType.value.map((r) => r.certified),
            itemStyle: { color: '#00b42a', borderRadius: [3, 3, 0, 0] },
          },
          {
            name: '平均健康分',
            type: 'line',
            yAxisIndex: 1,
            smooth: true,
            data: cockpitByAssetType.value.map((r) => r.avgScore),
            itemStyle: { color: '#ff7d00' },
          },
        ],
      });
      typeChartInst.resize();
    }
  });
}

async function loadGovernanceCockpit() {
  cockpitLoading.value = true;
  try {
    const res = await dmpApi.getAssetGovernanceOverview();
    if (res) {
      cockpitInspectedAt.value = res.inspectedAt || '';
      if (res.kpis) cockpitKpis.value = res.kpis;
      cockpitByAssetType.value = res.byAssetType || [];
      cockpitDomains.value = res.byDomain || [];
      cockpitLifecycleDist.value = res.lifecycleDistribution || [];
      cockpitIssueSummary.value = res.issueSummary || [];
      cockpitRecentActions.value = res.recentActions || [];

      const scoreMap: Record<string, number> = {};
      for (const item of res.inspectionItems || []) {
        if (item?.urn && typeof item.govScore === 'number') {
          scoreMap[item.urn] = item.govScore;
        }
      }
      emit('overview-loaded', {
        zombieCount: Number(res.kpis?.zombieCount ?? 0),
        govScoreMap: scoreMap,
      });

      if (cockpitFilters.tier === 'ALL' && !cockpitFilters.issueType && !cockpitFilters.domain) {
        cockpitInspectionItems.value = res.inspectionItems || [];
      } else {
        await runCockpitInspection();
      }
      renderCockpitCharts();
    }
  } catch (e: any) {
    Message.error(e?.message || '加载资产治理驾驶舱失败');
  } finally {
    cockpitLoading.value = false;
  }
}

async function runCockpitInspection() {
  cockpitLoading.value = true;
  try {
    const res = await dmpApi.runAssetLifecycleInspection({
      tier: cockpitFilters.tier === 'ALL' ? undefined : cockpitFilters.tier,
      issueType: cockpitFilters.issueType || undefined,
      domain: cockpitFilters.domain || undefined,
    });
    cockpitInspectedAt.value = res?.inspectedAt || cockpitInspectedAt.value;
    if (res?.kpis) cockpitKpis.value = res.kpis;
    cockpitInspectionItems.value = res?.items || [];
  } catch (e: any) {
    Message.error(e?.message || '执行冷热生命周期巡检失败');
  } finally {
    cockpitLoading.value = false;
  }
}

function toggleCockpitIssueFilter(issueType: string) {
  cockpitFilters.issueType = cockpitFilters.issueType === issueType ? '' : issueType;
  runCockpitInspection();
}

function resetCockpitFilters() {
  cockpitFilters.tier = 'ALL';
  cockpitFilters.issueType = '';
  cockpitFilters.domain = undefined;
  loadGovernanceCockpit();
}

function openLifecycleModal(
  item: any,
  actionType: 'MARK_DEPRECATED' | 'ARCHIVE' | 'SET_TTL' | 'KEEP_ACTIVE'
) {
  lifecycleDraft.assetUrn = item.urn;
  lifecycleDraft.assetName = item.name || item.code;
  lifecycleDraft.assetType = item.assetType || 'TABLE';
  lifecycleDraft.actionType = actionType;
  lifecycleDraft.ttlDays = item.ttlDays || 90;
  lifecycleDraft.operator = 'admin';
  lifecycleDraft.reason = '';
  lifecycleModalVisible.value = true;
}

async function submitLifecycleAction() {
  lifecycleSaving.value = true;
  try {
    await dmpApi.applyAssetLifecycleAction({
      assetUrn: lifecycleDraft.assetUrn,
      assetName: lifecycleDraft.assetName,
      assetType: lifecycleDraft.assetType,
      actionType: lifecycleDraft.actionType,
      ttlDays: lifecycleDraft.actionType === 'SET_TTL' ? lifecycleDraft.ttlDays : 0,
      operator: lifecycleDraft.operator,
      reason: lifecycleDraft.reason,
    });
    Message.success('生命周期处置已生效并记录审计');
    lifecycleModalVisible.value = false;
    await loadGovernanceCockpit();
    emit('refresh-all');
  } catch (e: any) {
    Message.error(e?.message || '提交生命周期处置失败');
  } finally {
    lifecycleSaving.value = false;
  }
}

const handleCockpitResize = () => {
  lifecycleChartInst?.resize();
  typeChartInst?.resize();
};

watch(
  () => props.isActive,
  (active) => {
    if (active) {
      renderCockpitCharts();
    }
  }
);

onMounted(() => {
  window.addEventListener('resize', handleCockpitResize);
  loadGovernanceCockpit();
});

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleCockpitResize);
  lifecycleChartInst?.dispose();
  typeChartInst?.dispose();
  lifecycleChartInst = null;
  typeChartInst = null;
});

defineExpose({ loadGovernanceCockpit });
</script>

<style scoped>
.cockpit-kpi-grid {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}
@media (max-width: 1200px) {
  .cockpit-kpi-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
@media (max-width: 640px) {
  .cockpit-kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
.cockpit-kpi-card {
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
}
.ck-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.ck-val {
  font-size: 22px;
  font-weight: 700;
  margin-top: 4px;
  font-variant-numeric: tabular-nums;
}
.ck-unit {
  font-size: 12px;
  font-weight: 500;
  color: var(--dmp-text-secondary);
}
.ck-sub {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  margin-top: 4px;
}
.cockpit-charts-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
@media (max-width: 960px) {
  .cockpit-charts-grid {
    grid-template-columns: 1fr;
  }
}
.cockpit-chart-card {
  padding: 12px 14px;
}
.cockpit-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}
.cockpit-section-title {
  font-size: 13.5px;
  font-weight: 700;
}
.cockpit-chart-box {
  width: 100%;
  height: 230px;
}
.cockpit-issue-strip {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 14px;
  margin-bottom: 14px;
  border-radius: 10px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
}
.cockpit-issue-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text);
  cursor: pointer;
  font-size: 12px;
  transition: border-color 0.14s ease, background 0.14s ease;
}
.cockpit-issue-chip:hover,
.cockpit-issue-chip.active {
  border-color: #165dff;
  background: rgba(22, 93, 255, 0.08);
}
</style>
