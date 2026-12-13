<template>
  <a-drawer
    :visible="visible"
    :width="760"
    title="全链路变更影响评估与 Schema 漂移联动中心"
    :footer="false"
    @cancel="emit('update:visible', false)"
  >
    <a-tabs v-model:active-key="activeTab" size="small" @change="onTabChange">
      <!-- Tab 1: What-If 6 类资产变更模拟评估 -->
      <a-tab-pane key="WHAT_IF" title="What-If 变更模拟评估">
        <div class="imp-form-box">
          <a-space wrap size="small" style="width: 100%">
            <a-input
              v-model="form.targetNodeId"
              size="small"
              style="width: 310px"
              placeholder="输入表、字段(schema.table.col)或资产节点 ID"
            />
            <a-select v-model="form.changeType" size="small" style="width: 160px">
              <a-option value="DROP_COLUMN">删除字段 (DROP_COLUMN)</a-option>
              <a-option value="MODIFY_TYPE">修改类型 (MODIFY_TYPE)</a-option>
              <a-option value="DROP_TABLE">下线/删表 (DROP_TABLE)</a-option>
              <a-option value="LOGIC_CHANGE">口径变更 (LOGIC_CHANGE)</a-option>
              <a-option value="OFFLINE_ASSET">资产下线 (OFFLINE_ASSET)</a-option>
            </a-select>
            <a-select v-model="form.depth" size="small" style="width: 90px">
              <a-option :value="3">深度 3</a-option>
              <a-option :value="5">深度 5</a-option>
              <a-option :value="6">深度 6</a-option>
              <a-option :value="8">深度 8</a-option>
            </a-select>
            <a-button type="primary" size="small" :loading="assessing" @click="runAssessment">
              评估爆炸半径
            </a-button>
          </a-space>
        </div>

        <div v-if="report" class="imp-report-body">
          <!-- 风险总览卡 -->
          <div class="imp-score-banner">
            <div class="imp-score-left">
              <div class="imp-score-num" :style="{ color: riskColor(report.riskLevel) }">
                {{ report.riskScore }}
                <span class="imp-score-unit">/ 100</span>
              </div>
              <div>
                <a-space size="mini">
                  <a-tag :color="riskTagColor(report.riskLevel)" size="small">{{ riskLabel(report.riskLevel) }}</a-tag>
                  <code class="imp-mono">{{ report.targetNodeId }}</code>
                </a-space>
                <div class="imp-sub">
                  波及下游资产 {{ report.totalImpactedAssets }} 个 · 下游字段 {{ report.impactedColumnCount }} 个 · DQC 规则 {{ report.affectedDqcRules?.length || 0 }} 条
                </div>
              </div>
            </div>
            <a-button size="small" type="outline" @click="drillAndClose(report.targetNodeId)">
              在血缘图谱中定位
            </a-button>
          </div>

          <!-- 6 类资产爆炸半径分布 -->
          <div class="imp-type-grid">
            <div v-for="t in sixAssetTypes" :key="t.key" class="imp-type-card">
              <div class="imp-type-label">
                <span class="imp-dot" :style="{ background: t.color }" />
                {{ t.label }}
              </div>
              <div class="imp-type-val">{{ report.impactByType?.[t.key] || 0 }}</div>
            </div>
          </div>

          <!-- 受影响资产责任人 -->
          <div class="imp-section">
            <div class="imp-section-title">受影响资产责任人清单（{{ report.affectedOwners?.length || 0 }} 位）</div>
            <div v-if="report.affectedOwners?.length" class="imp-owner-list">
              <div v-for="o in report.affectedOwners" :key="o.owner" class="imp-owner-row">
                <a-tag color="arcoblue" size="small">@{{ o.owner }} ({{ o.assetCount }})</a-tag>
                <span class="imp-sub">{{ o.assets.slice(0, 4).join('、') }}<span v-if="o.assets.length > 4"> 等 {{ o.assets.length }} 项</span></span>
              </div>
            </div>
            <div v-else class="imp-sub">暂无受影响的下游资产责任人</div>
          </div>

          <!-- 治理建议 -->
          <div class="imp-section">
            <div class="imp-section-title">变更治理建议</div>
            <ul class="imp-rec-list">
              <li v-for="(r, idx) in report.recommendations" :key="idx">{{ r }}</li>
            </ul>
          </div>

          <!-- 一键推送预警 -->
          <div class="imp-notify-box">
            <div class="imp-section-title">一键推送变更预警通知（飞书 / 钉钉 / Webhook）</div>
            <a-space wrap size="small" style="width: 100%">
              <a-select v-model="notifyForm.channelCode" size="small" style="width: 210px" allow-clear placeholder="默认启用告警通道">
                <a-option v-for="ch in alertChannels" :key="ch.channel_code" :value="ch.channel_code">
                  {{ ch.channel_name }} ({{ ch.channel_type }})
                </a-option>
              </a-select>
              <a-input v-model="notifyForm.note" size="small" style="width: 260px" placeholder="补充变更窗口或兼容方案说明" />
              <a-button type="primary" status="warning" size="small" :loading="notifying" @click="sendImpactNotify">
                推送变更预警
              </a-button>
            </a-space>
          </div>
        </div>
      </a-tab-pane>

      <!-- Tab 2: Schema 漂移自动联动血缘巡检 -->
      <a-tab-pane key="DRIFT" title="Schema 漂移联动预警">
        <div class="imp-drift-bar">
          <a-space size="small">
            <a-button type="primary" size="small" :loading="scanningDrift" @click="loadDriftImpacts(false)">
              巡检 Schema 漂移影响
            </a-button>
            <a-button type="outline" status="warning" size="small" :loading="scanningDrift" @click="loadDriftImpacts(true)">
              巡检并自动告警高危漂移
            </a-button>
          </a-space>
          <span class="imp-sub">
            共检出 {{ driftResult.scannedCount }} 条破坏性变更，其中高危 {{ driftResult.highRiskCount }} 条
          </span>
        </div>

        <a-table
          :data="driftResult.items"
          :pagination="{ pageSize: 6 }"
          size="small"
          :bordered="{ wrapper: true }"
        >
          <template #columns>
            <a-table-column title="风险" :width="92">
              <template #cell="{ record }">
                <a-tag :color="riskTagColor(record.riskLevel)" size="small">
                  {{ record.riskLevel }} ({{ record.riskScore }})
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="漂移类型" data-index="schemaChangeType" :width="145">
              <template #cell="{ record }">
                <a-tag size="small" color="orangered" bordered>{{ record.schemaChangeType }}</a-tag>
              </template>
            </a-table-column>
            <a-table-column title="变更对象" data-index="targetNodeId" ellipsis tooltip>
              <template #cell="{ record }">
                <a-link class="imp-mono" @click="drillAndClose(record.targetNodeId)">{{ record.targetNodeId }}</a-link>
              </template>
            </a-table-column>
            <a-table-column title="波及资产" data-index="totalImpactedAssets" :width="84" />
            <a-table-column title="检出时间" data-index="detectedAt" :width="145" ellipsis />
          </template>
        </a-table>
      </a-tab-pane>

      <!-- Tab 3: 变更预警审计台账 -->
      <a-tab-pane key="ALERTS" title="预警推送台账">
        <a-table
          :data="alertLogs"
          :pagination="{ pageSize: 8 }"
          size="small"
          :bordered="{ wrapper: true }"
        >
          <template #columns>
            <a-table-column title="风险" :width="96">
              <template #cell="{ record }">
                <a-tag :color="riskTagColor(record.risk_level)" size="small">
                  {{ record.risk_level }} ({{ record.risk_score }})
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="变更对象" data-index="target_node_id" ellipsis tooltip />
            <a-table-column title="类型" data-index="change_type" :width="110" />
            <a-table-column title="波及" data-index="impacted_total" :width="62" />
            <a-table-column title="推送状态" data-index="notify_status" :width="94">
              <template #cell="{ record }">
                <a-tag size="small" :color="record.notify_status === 'SENT' || record.notify_status === 'DRY_RUN' ? 'green' : 'arcoblue'">
                  {{ record.notify_status }}
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="时间" data-index="created_at" :width="145" ellipsis />
          </template>
        </a-table>
      </a-tab-pane>
    </a-tabs>
  </a-drawer>
</template>

<script setup lang="ts">
import { reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const props = defineProps<{
  visible: boolean;
  initialNodeId?: string;
  initialTab?: 'WHAT_IF' | 'DRIFT' | 'ALERTS';
}>();

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void;
  (e: 'drill', nodeId: string): void;
}>();

const activeTab = ref<'WHAT_IF' | 'DRIFT' | 'ALERTS'>('WHAT_IF');
const assessing = ref(false);
const notifying = ref(false);
const scanningDrift = ref(false);

const form = reactive({
  targetNodeId: 'dwd.dwd_trade_order_detail.pay_amt',
  changeType: 'DROP_COLUMN',
  depth: 6,
});

const notifyForm = reactive({
  channelCode: '',
  note: '',
});

const report = ref<any>(null);
const alertChannels = ref<any[]>([]);
const alertLogs = ref<any[]>([]);
const driftResult = ref<{ scannedCount: number; highRiskCount: number; notifiedCount: number; items: any[] }>({
  scannedCount: 0,
  highRiskCount: 0,
  notifiedCount: 0,
  items: [],
});

const sixAssetTypes = [
  { key: 'TABLE', label: '物理表', color: '#165dff' },
  { key: 'MODEL', label: '语义模型', color: '#531dab' },
  { key: 'METRIC', label: '指标', color: '#ff7d00' },
  { key: 'API', label: '开放 API', color: '#0fc6c2' },
  { key: 'REPORT', label: '电子表格', color: '#eb2f96' },
  { key: 'DASHBOARD', label: '业务看板', color: '#00b42a' },
];

watch(
  () => props.visible,
  async (v) => {
    if (!v) return;
    if (props.initialTab) activeTab.value = props.initialTab;
    if (props.initialNodeId) {
      form.targetNodeId = props.initialNodeId;
      form.changeType = props.initialNodeId.includes(':')
        ? 'OFFLINE_ASSET'
        : props.initialNodeId.split('.').length >= 3
          ? 'DROP_COLUMN'
          : 'DROP_TABLE';
    }
    await loadChannels();
    if (activeTab.value === 'WHAT_IF') {
      await runAssessment();
    } else if (activeTab.value === 'DRIFT') {
      await loadDriftImpacts(false);
    } else {
      await loadAlerts();
    }
  }
);

function riskColor(level?: string) {
  if (level === 'CRITICAL') return '#f53f3f';
  if (level === 'HIGH') return '#ff7d00';
  if (level === 'MEDIUM') return '#f7ba1e';
  return '#00b42a';
}

function riskTagColor(level?: string) {
  if (level === 'CRITICAL') return 'red';
  if (level === 'HIGH') return 'orangered';
  if (level === 'MEDIUM') return 'gold';
  return 'green';
}

function riskLabel(level?: string) {
  if (level === 'CRITICAL') return '阻断级 CRITICAL';
  if (level === 'HIGH') return '高风险 HIGH';
  if (level === 'MEDIUM') return '中风险 MEDIUM';
  return '低风险 LOW';
}

async function runAssessment() {
  if (!form.targetNodeId.trim()) {
    Message.warning('请输入要模拟变更的节点 ID');
    return;
  }
  assessing.value = true;
  try {
    report.value = await dmpApi.assessLineageChangeImpact({
      targetNodeId: form.targetNodeId.trim(),
      changeType: form.changeType,
      depth: form.depth,
    });
  } catch (e: any) {
    Message.error(e.message || '变更影响评估失败');
  } finally {
    assessing.value = false;
  }
}

async function sendImpactNotify() {
  if (!form.targetNodeId.trim()) return;
  notifying.value = true;
  try {
    const res = await dmpApi.notifyLineageChangeImpact({
      targetNodeId: form.targetNodeId.trim(),
      changeType: form.changeType,
      depth: form.depth,
      channelCode: notifyForm.channelCode || undefined,
      note: notifyForm.note || undefined,
    });
    Message.success(`预警已处理 [${res.notifyStatus}]：${res.notifyMessage}`);
    await loadAlerts();
  } catch (e: any) {
    Message.error(e.message || '推送变更预警失败');
  } finally {
    notifying.value = false;
  }
}

async function loadDriftImpacts(autoNotify: boolean) {
  scanningDrift.value = true;
  try {
    driftResult.value = await dmpApi.scanSchemaDriftImpacts(20, autoNotify);
    if (autoNotify) {
      Message.success(`Schema 漂移巡检完成：高危 ${driftResult.value.highRiskCount} 条，新触发预警 ${driftResult.value.notifiedCount} 条`);
      await loadAlerts();
    }
  } catch (e: any) {
    Message.error(e.message || 'Schema 漂移巡检失败');
  } finally {
    scanningDrift.value = false;
  }
}

async function loadAlerts() {
  try {
    const res = await dmpApi.listLineageImpactAlerts(30);
    alertLogs.value = res.items || [];
  } catch {
    // ignore
  }
}

async function loadChannels() {
  try {
    const res = await dmpApi.listAlertChannels();
    alertChannels.value = res.items || [];
  } catch {
    // ignore
  }
}

async function onTabChange(key: string | number) {
  if (key === 'DRIFT') await loadDriftImpacts(false);
  else if (key === 'ALERTS') await loadAlerts();
}

function drillAndClose(nodeId: string) {
  emit('update:visible', false);
  emit('drill', nodeId);
}
</script>

<style scoped>
.imp-form-box {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 12px;
}
.imp-score-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
  margin-bottom: 12px;
}
.imp-score-left {
  display: flex;
  align-items: center;
  gap: 14px;
}
.imp-score-num {
  font-size: 28px;
  font-weight: 800;
  line-height: 1;
}
.imp-score-unit {
  font-size: 12px;
  font-weight: 500;
  color: var(--dmp-text-secondary);
}
.imp-sub {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  margin-top: 3px;
}
.imp-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.imp-type-grid {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 8px;
  margin-bottom: 12px;
}
.imp-type-card {
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
  text-align: center;
}
.imp-type-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.imp-type-val {
  font-size: 18px;
  font-weight: 700;
  margin-top: 4px;
  color: var(--dmp-text);
}
.imp-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}
.imp-section {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
  margin-bottom: 10px;
}
.imp-section-title {
  font-size: 12px;
  font-weight: 600;
  margin-bottom: 8px;
  color: var(--dmp-text);
}
.imp-owner-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.imp-owner-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.imp-rec-list {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--dmp-text);
}
.imp-notify-box {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px dashed var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.imp-drift-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 10px;
}
</style>
