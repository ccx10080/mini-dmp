<template>
  <div class="dmp-card">
    <a-tabs v-model:active-key="activeTab" type="rounded" @change="onTabChange">
      <a-tab-pane key="dashboard" title="质量总览">
        <QualityScoreDashboard ref="dashboardRef" @drill-table="onDrillTable" />
      </a-tab-pane>

      <a-tab-pane key="dqc" title="规则与监控">
        <div class="dqc-panel">
          <!-- 精简状态摘要 + 子视图切换（告别双大表上下堆叠） -->
          <div class="dqc-summary-strip">
            <a-space size="small" wrap>
              <a-radio-group v-model="dqcSubTab" type="button" size="small">
                <a-radio value="rules">DQC 规则 ({{ dqcRules.length }})</a-radio>
                <a-radio value="logs">
                  校验日志 ({{ dqcLogs.length }}<span v-if="failedLogCount" style="color: #f53f3f"> · {{ failedLogCount }} 异常</span>)
                </a-radio>
              </a-radio-group>
              <a-tag size="small" color="arcoblue" bordered>覆盖 {{ coveredTableCount }} 张表 · 启用 {{ enabledRuleCount }} 条</a-tag>
              <a-tag size="small" color="red" bordered>BLOCK 阻断 {{ blockRuleCount }} 条</a-tag>
              <a-tag size="small" :color="passRate >= 90 ? 'green' : 'orange'" bordered>最近通过率 {{ passRate }}%</a-tag>
            </a-space>

            <a-space size="small">
              <a-button size="small" type="outline" status="success" @click="profileDrawerVisible = true">
                数据剖析与推荐
              </a-button>
              <a-button type="primary" size="small" @click="openNewRuleModal">
                <template #icon><icon-plus /></template>
                新增 DQC 规则
              </a-button>
            </a-space>
          </div>

          <!-- 筛选与执行工具栏 -->
          <div class="dqc-toolbar">
            <a-space wrap size="small">
              <a-select
                v-model="filterTableId"
                size="small"
                style="width: 240px"
                allow-clear
                allow-search
                placeholder="按资产表筛选（默认全部）"
                @change="loadDqc"
              >
                <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>

              <a-select
                v-if="dqcSubTab === 'rules'"
                v-model="filterDimension"
                size="small"
                style="width: 140px"
                allow-clear
                placeholder="按质量维度筛选"
                @change="loadDqc"
              >
                <a-option value="COMPLETENESS">完整性</a-option>
                <a-option value="UNIQUENESS">唯一性</a-option>
                <a-option value="VALIDITY">有效性</a-option>
                <a-option value="CONSISTENCY">一致性</a-option>
                <a-option value="ACCURACY">准确性</a-option>
                <a-option value="TIMELINESS">及时性</a-option>
              </a-select>

              <a-input
                v-model="runBizDate"
                size="small"
                style="width: 124px"
                placeholder="业务日期"
              />

              <a-button
                type="outline"
                size="small"
                :loading="runningDqc"
                :disabled="!effectiveRunTableId"
                @click="runDqc(effectiveRunTableId!)"
              >
                执行所选表校验
              </a-button>
              <a-button size="small" :loading="loading" @click="loadDqc">刷新</a-button>
            </a-space>
          </div>

          <!-- 子视图 1：DQC 规则列表 -->
          <a-table
            v-if="dqcSubTab === 'rules'"
            :data="dqcRules"
            :loading="loading"
            :pagination="{ pageSize: 10 }"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="规则编码 / 名称" :width="210">
                <template #cell="{ record }">
                  <div class="dqc-mono" style="font-weight: 600">{{ record.rule_code }}</div>
                  <div v-if="record.rule_name" class="dqc-kpi-sub">{{ record.rule_name }}</div>
                </template>
              </a-table-column>
              <a-table-column title="目标资产表" :width="210">
                <template #cell="{ record }">
                  <span class="dqc-mono">{{ tableLabel(record.table_id) }}</span>
                </template>
              </a-table-column>
              <a-table-column title="维度 / 类型" :width="155">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-tag size="small" color="purple">{{ dimLabel(record.dimension) }}</a-tag>
                    <a-tag size="small" color="arcoblue">{{ record.rule_type }}</a-tag>
                  </a-space>
                </template>
              </a-table-column>
              <a-table-column title="阈值模式 / 表达式" :width="155">
                <template #cell="{ record }">
                  <a-tag size="small" :color="record.threshold_mode && record.threshold_mode !== 'STATIC' ? 'orangered' : 'gray'">
                    {{ modeLabel(record.threshold_mode) }}
                  </a-tag>
                  <code class="dqc-mono" style="margin-left: 4px">{{ record.threshold_expr || '== 0' }}</code>
                </template>
              </a-table-column>
              <a-table-column title="级别" data-index="severity" :width="80">
                <template #cell="{ record }">
                  <a-tag :color="record.severity === 'BLOCK' ? 'red' : 'orange'" bordered size="small">
                    {{ record.severity }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="启用" :width="68">
                <template #cell="{ record }">
                  <a-switch
                    size="small"
                    :model-value="record.enabled !== false"
                    @change="(val) => onToggleRule(record.id, Boolean(val))"
                  />
                </template>
              </a-table-column>
              <a-table-column title="校验 SQL" data-index="check_expr" :ellipsis="true" :tooltip="true" />
              <a-table-column title="操作" :width="225" fixed="right">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button size="mini" type="outline" @click="runSingleRule(record)">校验</a-button>
                    <a-button size="mini" @click="openRuleTrend(record.id)">趋势</a-button>
                    <a-button size="mini" @click="openEditRuleModal(record)">编辑</a-button>
                    <a-popconfirm content="确认删除该 DQC 规则？" @ok="removeRule(record.id)">
                      <a-button size="mini" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>

          <!-- 子视图 2：最近校验日志 -->
          <a-table
            v-else
            :data="dqcLogs"
            :loading="loading"
            :pagination="{ pageSize: 12 }"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="规则编码" data-index="rule_code" :width="175" />
              <a-table-column title="资产表" :width="200">
                <template #cell="{ record }">
                  <span class="dqc-mono">{{ tableLabel(record.table_id) }}</span>
                </template>
              </a-table-column>
              <a-table-column title="引擎" data-index="engine_type" :width="85">
                <template #cell="{ record }">
                  <a-tag size="small" color="gray">{{ record.engine_type || 'DUCKDB' }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="状态" data-index="status" :width="95">
                <template #cell="{ record }">
                  <a-tag :color="record.status === 'PASSED' ? 'green' : 'red'" bordered size="small">
                    {{ record.status }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="实际值 / 基线波动" :width="190">
                <template #cell="{ record }">
                  <div class="dqc-mono">
                    <b>{{ record.actual_value }}</b>
                    <span v-if="record.deviation_pct != null" :style="{ color: Math.abs(record.deviation_pct) > 20 ? '#f53f3f' : '#00b42a', marginLeft: '4px' }">
                      ({{ record.deviation_pct > 0 ? '+' : '' }}{{ record.deviation_pct }}%)
                    </span>
                  </div>
                  <div class="dqc-kpi-sub">{{ record.expected_desc || '== 0' }}</div>
                </template>
              </a-table-column>
              <a-table-column title="异常说明" data-index="error_message" :ellipsis="true" :tooltip="true" />
              <a-table-column title="耗时(ms)" data-index="executed_ms" :width="85" />
              <a-table-column title="执行时间" data-index="executed_at" :width="160" />
              <a-table-column title="坏数据" :width="95" fixed="right">
                <template #cell="{ record }">
                  <a-button
                    v-if="record.has_samples"
                    size="mini"
                    type="outline"
                    status="warning"
                    @click="openSampleDrawer(record.id)"
                  >
                    抽样明细
                  </a-button>
                  <span v-else class="dqc-kpi-sub">—</span>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>
      </a-tab-pane>

      <a-tab-pane key="ops" title="工单与巡检">
        <div class="dqc-ops-bar">
          <a-radio-group v-model="opsSubTab" type="button" size="small" @change="onOpsSubChange">
            <a-radio value="incidents">异常工单与归因</a-radio>
            <a-radio value="plans">独立定时巡检计划</a-radio>
          </a-radio-group>
        </div>
        <QualityIncidentPanel v-show="opsSubTab === 'incidents'" ref="incidentPanelRef" />
        <QualityPlanPanel v-show="opsSubTab === 'plans'" ref="planPanelRef" :table-options="tableOptions" />
      </a-tab-pane>

      <a-tab-pane key="reconcile" title="跨库对账">
        <ReconcilePanel />
      </a-tab-pane>
    </a-tabs>

    <QualityRuleModal
      v-model:visible="ruleModalVisible"
      :editing-rule="editingRule"
      :templates="dqcTemplates"
      :table-options="tableOptions"
      :default-table-id="filterTableId"
      @saved="loadDqc"
    />

    <QualitySampleDrawer
      v-model:visible="sampleDrawerVisible"
      :log-id="activeSampleLogId"
    />

    <QualityProfileDrawer
      v-model:visible="profileDrawerVisible"
      :table-options="tableOptions"
      :default-table-id="effectiveRunTableId"
      :biz-date="runBizDate"
      @adopted="loadDqc"
    />

    <QualityRuleTrendModal
      v-model:visible="trendModalVisible"
      :rule-id="activeTrendRuleId"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import ReconcilePanel from '../components/ReconcilePanel.vue';
import QualityRuleModal from '../components/quality/QualityRuleModal.vue';
import QualitySampleDrawer from '../components/quality/QualitySampleDrawer.vue';
import QualityProfileDrawer from '../components/quality/QualityProfileDrawer.vue';
import QualityScoreDashboard from '../components/quality/QualityScoreDashboard.vue';
import QualityRuleTrendModal from '../components/quality/QualityRuleTrendModal.vue';
import QualityIncidentPanel from '../components/quality/QualityIncidentPanel.vue';
import QualityPlanPanel from '../components/quality/QualityPlanPanel.vue';

const activeTab = ref('dashboard');
const dqcSubTab = ref<'rules' | 'logs'>('rules');
const opsSubTab = ref<'incidents' | 'plans'>('incidents');

const dashboardRef = ref<InstanceType<typeof QualityScoreDashboard> | null>(null);
const incidentPanelRef = ref<InstanceType<typeof QualityIncidentPanel> | null>(null);
const planPanelRef = ref<InstanceType<typeof QualityPlanPanel> | null>(null);
const loading = ref(false);
const runningDqc = ref(false);

const tableOptions = ref<Array<{ id: number; layer: string; fullName: string }>>([]);
const dqcTemplates = ref<any[]>([]);
const filterTableId = ref<number | undefined>(undefined);
const filterDimension = ref<string | undefined>(undefined);
const runBizDate = ref<string>(new Date().toISOString().slice(0, 10));

const dqcRules = ref<any[]>([]);
const dqcLogs = ref<any[]>([]);

const ruleModalVisible = ref(false);
const editingRule = ref<any | null>(null);

const sampleDrawerVisible = ref(false);
const activeSampleLogId = ref<number | null>(null);
const profileDrawerVisible = ref(false);
const trendModalVisible = ref(false);
const activeTrendRuleId = ref<number | null>(null);

function modeLabel(m?: string) {
  if (m === 'FLUCTUATION') return '波动率';
  if (m === 'ZSCORE') return '3σ基线';
  return '静态';
}

const DIM_LABELS: Record<string, string> = {
  COMPLETENESS: '完整性',
  UNIQUENESS: '唯一性',
  VALIDITY: '有效性',
  CONSISTENCY: '一致性',
  ACCURACY: '准确性',
  TIMELINESS: '及时性',
};

function dimLabel(dim?: string) {
  return (dim && DIM_LABELS[dim]) || dim || '准确性';
}

const tableMap = computed(() => {
  const m = new Map<number, string>();
  tableOptions.value.forEach((t) => m.set(t.id, `[${t.layer}] ${t.fullName}`));
  return m;
});

function tableLabel(tableId: number) {
  return tableMap.value.get(tableId) || `Table #${tableId}`;
}

const effectiveRunTableId = computed(() => {
  if (filterTableId.value) return filterTableId.value;
  if (dqcRules.value.length) return dqcRules.value[0].table_id;
  return tableOptions.value[0]?.id;
});

const coveredTableCount = computed(() => new Set(dqcRules.value.map((r) => r.table_id)).size);
const enabledRuleCount = computed(() => dqcRules.value.filter((r) => r.enabled !== false).length);
const blockRuleCount = computed(() => dqcRules.value.filter((r) => r.severity === 'BLOCK').length);
const failedLogCount = computed(() => dqcLogs.value.filter((l) => l.status !== 'PASSED').length);
const passRate = computed(() => {
  if (!dqcLogs.value.length) return 100;
  const passed = dqcLogs.value.filter((l) => l.status === 'PASSED').length;
  return Math.round((passed / dqcLogs.value.length) * 100);
});

async function loadMeta() {
  try {
    const [tablesRes, tplRes] = await Promise.all([
      dmpApi.listTables(),
      dmpApi.listDqcTemplates(),
    ]);
    tableOptions.value = (tablesRes.items || []).map((t: any) => ({
      id: t.id,
      layer: t.layer || 'ODS',
      fullName: `${t.schema_name}.${t.table_name}`,
    }));
    dqcTemplates.value = tplRes.items || [];
  } catch {
    // ignore
  }
}

async function loadDqc() {
  loading.value = true;
  try {
    const [rules, logs] = await Promise.all([
      dmpApi.listDqcRules(filterTableId.value, filterDimension.value),
      dmpApi.listDqcLogs(filterTableId.value, 50),
    ]);
    dqcRules.value = rules.items || [];
    dqcLogs.value = logs.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载 DQC 数据失败');
  } finally {
    loading.value = false;
  }
}

async function runDqc(tableId: number) {
  runningDqc.value = true;
  try {
    const res = await dmpApi.runDqcForTable(tableId, runBizDate.value || undefined, false);
    const items = res.results || [];
    const failed = items.filter((i: any) => i.status !== 'PASSED').length;
    if (failed > 0) {
      Message.warning(`${tableLabel(tableId)} 校验完成：共 ${items.length} 条，${failed} 条未通过`);
    } else {
      Message.success(`${tableLabel(tableId)} 全部 ${items.length} 条质量规则校验通过`);
    }
    await loadDqc();
  } catch (e: any) {
    Message.error(e.message || '执行质量校验失败');
    await loadDqc();
  } finally {
    runningDqc.value = false;
  }
}

async function runSingleRule(rule: any) {
  try {
    const res = await dmpApi.runSingleDqcRule(rule.id, runBizDate.value || undefined);
    if (res.passed) {
      Message.success(`规则 ${rule.rule_code} 校验通过（实际值=${res.actualValue}）`);
    } else {
      Message.warning(`规则 ${rule.rule_code} 未通过：${res.errorMessage || res.status}`);
    }
    await loadDqc();
  } catch (e: any) {
    Message.error(e.message || '执行单条规则失败');
  }
}

async function onToggleRule(ruleId: number, enabled: boolean) {
  try {
    await dmpApi.toggleDqcRule(ruleId, enabled);
    Message.success(enabled ? '已启用该规则' : '已停用该规则');
    await loadDqc();
  } catch (e: any) {
    Message.error(e.message || '切换状态失败');
  }
}

async function removeRule(ruleId: number) {
  try {
    await dmpApi.deleteDqcRule(ruleId);
    Message.success('已删除 DQC 规则');
    await loadDqc();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

function openNewRuleModal() {
  editingRule.value = null;
  ruleModalVisible.value = true;
}

function openEditRuleModal(rule: any) {
  editingRule.value = rule;
  ruleModalVisible.value = true;
}

function openSampleDrawer(logId: number) {
  activeSampleLogId.value = logId;
  sampleDrawerVisible.value = true;
}

function openRuleTrend(ruleId: number) {
  activeTrendRuleId.value = ruleId;
  trendModalVisible.value = true;
}

function onDrillTable(tableId: number) {
  filterTableId.value = tableId;
  activeTab.value = 'dqc';
  dqcSubTab.value = 'rules';
  loadDqc();
}

function onOpsSubChange(val: any) {
  if (val === 'incidents') incidentPanelRef.value?.refresh();
  else planPanelRef.value?.refresh();
}

function onTabChange(key: string | number) {
  if (key === 'dashboard') {
    dashboardRef.value?.refresh();
  } else if (key === 'ops') {
    if (opsSubTab.value === 'incidents') incidentPanelRef.value?.refresh();
    else planPanelRef.value?.refresh();
  }
}

onMounted(async () => {
  await loadMeta();
  await loadDqc();
});
</script>

<style scoped>
.dqc-panel {
  margin-top: 8px;
}
.dqc-summary-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
  margin-bottom: 12px;
}
.dqc-ops-bar {
  margin: 8px 0 12px;
}
.dqc-kpi-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.dqc-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.dqc-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
</style>
