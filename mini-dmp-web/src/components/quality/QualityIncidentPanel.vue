<template>
  <div class="inc-wrap">
    <!-- 顶部 4 个核心指标卡 -->
    <div class="inc-kpi-grid">
      <div class="inc-kpi-card">
        <div class="inc-kpi-label">待处理工单 (OPEN)</div>
        <div class="inc-kpi-val" :class="{ 'is-red': (summary.openCount || 0) > 0 }">
          {{ summary.openCount ?? 0 }}
        </div>
        <div class="inc-kpi-sub">其中强阻断级 {{ summary.blockedOpenCount ?? 0 }} 条</div>
      </div>
      <div class="inc-kpi-card">
        <div class="inc-kpi-label">跟进排查中 (ACK)</div>
        <div class="inc-kpi-val is-orange">{{ summary.ackCount ?? 0 }}</div>
        <div class="inc-kpi-sub">已认领定位上游根因</div>
      </div>
      <div class="inc-kpi-card">
        <div class="inc-kpi-label">已闭环恢复 (RESOLVED)</div>
        <div class="inc-kpi-val is-green">{{ summary.resolvedCount ?? 0 }}</div>
        <div class="inc-kpi-sub">支持一键重跑复测自动闭环</div>
      </div>
      <div class="inc-kpi-card">
        <div class="inc-kpi-label">静默降噪抑制</div>
        <div class="inc-kpi-val">{{ summary.suppressedAlertCount ?? 0 }}</div>
        <div class="inc-kpi-sub">默认静默窗口 {{ summary.silenceMinutes ?? 30 }} 分钟防风暴</div>
      </div>
    </div>

    <!-- 筛选工具栏 -->
    <div class="inc-toolbar">
      <a-space wrap size="small">
        <a-select
          v-model="filterStatus"
          size="small"
          style="width: 140px"
          allow-clear
          placeholder="工单状态"
          @change="load"
        >
          <a-option value="OPEN">OPEN 待处理</a-option>
          <a-option value="ACK">ACK 跟进中</a-option>
          <a-option value="RESOLVED">RESOLVED 已闭环</a-option>
          <a-option value="IGNORED">IGNORED 已忽略</a-option>
        </a-select>
        <a-select
          v-model="filterSeverity"
          size="small"
          style="width: 130px"
          allow-clear
          placeholder="严重级别"
          @change="load"
        >
          <a-option value="BLOCK">BLOCK 强阻断</a-option>
          <a-option value="WARN">WARN 告警</a-option>
        </a-select>
        <a-button size="small" :loading="loading" @click="load">刷新</a-button>
      </a-space>
      <div class="inc-kpi-sub">
        同一规则持续异常自动归并至现有活跃工单，并附带全链路血缘上下游归因
      </div>
    </div>

    <!-- 工单列表 -->
    <a-table
      :data="items"
      :loading="loading"
      :pagination="{ pageSize: 10 }"
      size="small"
      :bordered="{ wrapper: true, cell: false }"
    >
      <template #columns>
        <a-table-column title="工单编号 / 规则" :width="210">
          <template #cell="{ record }">
            <div class="inc-mono" style="font-weight: 600">{{ record.incidentCode }}</div>
            <div class="inc-kpi-sub inc-mono">{{ record.ruleCode }}</div>
          </template>
        </a-table-column>
        <a-table-column title="目标资产表" :width="195">
          <template #cell="{ record }">
            <span class="inc-mono">{{ record.tableName }}</span>
          </template>
        </a-table-column>
        <a-table-column title="级别 / 状态" :width="145">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-tag size="small" :color="record.severity === 'BLOCK' ? 'red' : 'orange'" bordered>
                {{ record.severity }}
              </a-tag>
              <a-tag size="small" :color="statusColor(record.status)">
                {{ record.status }}
              </a-tag>
            </a-space>
          </template>
        </a-table-column>
        <a-table-column title="触发 / 告警" :width="135">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-tag size="small" color="arcoblue">×{{ record.occurrenceCount }}</a-tag>
              <a-tag size="small" :color="alertColor(record.alertStatus)">
                {{ alertLabel(record.alertStatus) }}
              </a-tag>
            </a-space>
          </template>
        </a-table-column>
        <a-table-column title="血缘归因" :width="150">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-tag size="small" color="purple">上游 {{ record.upstreamCount || 0 }}</a-tag>
              <a-tag size="small" color="cyan">下游 {{ record.downstreamCount || 0 }}</a-tag>
            </a-space>
          </template>
        </a-table-column>
        <a-table-column title="实际值 / 异常详情" :ellipsis="true" :tooltip="true">
          <template #cell="{ record }">
            <span class="inc-mono"><b>{{ record.actualValue }}</b></span>
            <span class="inc-kpi-sub" style="margin-left: 6px">{{ record.errorMessage }}</span>
          </template>
        </a-table-column>
        <a-table-column title="责任人" data-index="assignee" :width="95" />
        <a-table-column title="最近触发" data-index="lastSeenAt" :width="155" />
        <a-table-column title="操作" :width="230" fixed="right">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-button size="mini" @click="openDetail(record)">归因详情</a-button>
              <a-button
                v-if="record.status === 'OPEN'"
                size="mini"
                type="outline"
                @click="quickTransition(record, 'ACK')"
              >
                认领
              </a-button>
              <a-button
                v-if="record.status === 'OPEN' || record.status === 'ACK'"
                size="mini"
                type="primary"
                status="success"
                :loading="rerunningId === record.id"
                @click="onRerun(record)"
              >
                重跑闭环
              </a-button>
            </a-space>
          </template>
        </a-table-column>
      </template>
    </a-table>

    <!-- 血缘归因与处理抽屉 -->
    <a-drawer
      v-model:visible="drawerVisible"
      :width="640"
      :title="activeIncident ? `质量工单归因：${activeIncident.incidentCode}` : '工单详情'"
      :footer="false"
    >
      <template v-if="activeIncident">
        <a-descriptions :column="2" size="small" bordered>
          <a-descriptions-item label="规则编码">{{ activeIncident.ruleCode }}</a-descriptions-item>
          <a-descriptions-item label="目标表">{{ activeIncident.tableName }}</a-descriptions-item>
          <a-descriptions-item label="当前状态">
            <a-tag :color="statusColor(activeIncident.status)" size="small">{{ activeIncident.status }}</a-tag>
          </a-descriptions-item>
          <a-descriptions-item label="告警状态">
            <a-tag :color="alertColor(activeIncident.alertStatus)" size="small">{{ alertLabel(activeIncident.alertStatus) }}</a-tag>
          </a-descriptions-item>
          <a-descriptions-item label="实际值 / 期望">
            {{ activeIncident.actualValue }}（期望 {{ activeIncident.expectedDesc }}）
          </a-descriptions-item>
          <a-descriptions-item label="累计触发">{{ activeIncident.occurrenceCount }} 次</a-descriptions-item>
          <a-descriptions-item label="异常说明" :span="2">
            {{ activeIncident.errorMessage || '—' }}
          </a-descriptions-item>
          <a-descriptions-item v-if="activeIncident.resolutionNote" label="处理记录" :span="2">
            {{ activeIncident.resolutionNote }}
          </a-descriptions-item>
        </a-descriptions>

        <div class="inc-section-title">上游根因候选资产（{{ activeIncident.upstreamCandidates?.length || 0 }}）</div>
        <div v-if="activeIncident.upstreamCandidates?.length" class="inc-chip-list">
          <a-tag v-for="u in activeIncident.upstreamCandidates" :key="u.id" color="purple" bordered>
            [{{ u.assetType }}] {{ u.displayName || u.id }}
          </a-tag>
        </div>
        <div v-else class="inc-kpi-sub">暂无上游血缘节点（可先在数据血缘页同步全链路血缘）</div>

        <div class="inc-section-title">下游波及资产影响面（{{ activeIncident.downstreamImpacts?.length || 0 }}）</div>
        <div v-if="activeIncident.downstreamImpacts?.length" class="inc-chip-list">
          <a-tag v-for="d in activeIncident.downstreamImpacts" :key="d.id" color="cyan" bordered>
            [{{ d.assetType }}] {{ d.displayName || d.id }}
          </a-tag>
        </div>
        <div v-else class="inc-kpi-sub">当前未发现下游消费资产</div>

        <div class="inc-section-title">人工状态流转与备注</div>
        <a-form :model="{ assignee: editAssignee, note: editNote }" layout="vertical" size="small">
          <a-form-item label="处理人">
            <a-input v-model="editAssignee" placeholder="如 data_team / alice" />
          </a-form-item>
          <a-form-item label="排查/闭环备注">
            <a-textarea v-model="editNote" :auto-size="{ minRows: 2, maxRows: 4 }" placeholder="记录根因分析或修复动作" />
          </a-form-item>
          <a-space>
            <a-button size="small" type="outline" @click="submitTransition('ACK')">标记跟进 (ACK)</a-button>
            <a-button size="small" type="primary" status="success" @click="submitTransition('RESOLVED')">手动闭环 (RESOLVED)</a-button>
            <a-button size="small" status="warning" @click="submitTransition('IGNORED')">忽略 (IGNORED)</a-button>
            <a-button
              size="small"
              type="primary"
              :loading="rerunningId === activeIncident.id"
              @click="onRerun(activeIncident)"
            >
              一键重跑复测
            </a-button>
          </a-space>
        </a-form>
      </template>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const loading = ref(false);
const filterStatus = ref<string | undefined>(undefined);
const filterSeverity = ref<string | undefined>(undefined);
const summary = ref<any>({});
const items = ref<any[]>([]);

const drawerVisible = ref(false);
const activeIncident = ref<any | null>(null);
const editAssignee = ref('');
const editNote = ref('');
const rerunningId = ref<number | null>(null);

function statusColor(st?: string) {
  if (st === 'OPEN') return 'red';
  if (st === 'ACK') return 'orangered';
  if (st === 'RESOLVED') return 'green';
  return 'gray';
}

function alertColor(st?: string) {
  if (st === 'SENT' || st === 'DRY_RUN') return 'green';
  if (st === 'SUPPRESSED') return 'orange';
  if (st === 'FAILED') return 'red';
  return 'gray';
}

function alertLabel(st?: string) {
  if (st === 'SENT') return '已推送';
  if (st === 'DRY_RUN') return '演练已推';
  if (st === 'SUPPRESSED') return '静默抑制';
  if (st === 'FAILED') return '推送失败';
  return '已记录';
}

async function load() {
  loading.value = true;
  try {
    const res = await dmpApi.listDqcIncidents({
      status: filterStatus.value,
      severity: filterSeverity.value,
      limit: 60,
    });
    summary.value = res.summary || {};
    items.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载质量工单失败');
  } finally {
    loading.value = false;
  }
}

function openDetail(rec: any) {
  activeIncident.value = rec;
  editAssignee.value = rec.assignee || 'data_team';
  editNote.value = rec.resolutionNote || '';
  drawerVisible.value = true;
}

async function quickTransition(rec: any, targetStatus: string) {
  try {
    await dmpApi.transitionDqcIncident(rec.id, { status: targetStatus, assignee: rec.assignee || 'admin' });
    Message.success(`工单 ${rec.incidentCode} 已更新为 ${targetStatus}`);
    await load();
  } catch (e: any) {
    Message.error(e.message || '工单状态流转失败');
  }
}

async function submitTransition(targetStatus: string) {
  if (!activeIncident.value) return;
  try {
    const updated = await dmpApi.transitionDqcIncident(activeIncident.value.id, {
      status: targetStatus,
      assignee: editAssignee.value,
      resolutionNote: editNote.value,
    });
    activeIncident.value = updated;
    Message.success(`工单状态已流转为 ${targetStatus}`);
    await load();
  } catch (e: any) {
    Message.error(e.message || '状态更新失败');
  }
}

async function onRerun(rec: any) {
  rerunningId.value = rec.id;
  try {
    const res = await dmpApi.rerunDqcIncident(rec.id, { operator: 'admin' });
    if (res.passed) {
      Message.success(`重跑验证通过，工单 ${rec.incidentCode} 已自动闭环！`);
    } else {
      Message.warning(`重跑仍未通过：${res.checkResult?.errorMessage || '请继续排查'}`);
    }
    if (activeIncident.value && activeIncident.value.id === rec.id) {
      activeIncident.value = res.incident;
    }
    await load();
  } catch (e: any) {
    Message.error(e.message || '重跑规则失败');
  } finally {
    rerunningId.value = null;
  }
}

onMounted(load);
defineExpose({ refresh: load });
</script>

<style scoped>
.inc-wrap { margin-top: 8px; }
.inc-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.inc-kpi-card {
  padding: 12px 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
}
.inc-kpi-label { font-size: 12px; color: var(--dmp-text-secondary); }
.inc-kpi-val { font-size: 22px; font-weight: 700; margin: 4px 0 2px; color: var(--dmp-text); }
.inc-kpi-sub { font-size: 11px; color: var(--dmp-text-secondary); }
.is-green { color: #00b42a; }
.is-orange { color: #ff7d00; }
.is-red { color: #f53f3f; }
.inc-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.inc-mono { font-family: ui-monospace, monospace; font-size: 12px; }
.inc-section-title {
  font-size: 13px;
  font-weight: 600;
  margin: 16px 0 8px;
  color: var(--dmp-text);
}
.inc-chip-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
</style>
