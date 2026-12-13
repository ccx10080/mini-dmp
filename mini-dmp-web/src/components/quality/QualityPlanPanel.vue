<template>
  <div class="plan-wrap">
    <div class="plan-toolbar">
      <div class="plan-sub">
        独立于 ETL 同步任务的 Quartz 定时质量巡检计划（组 <code>dmp-dqc-plan</code>），支持按单表 / 数仓分层 / 全库定时触发
      </div>
      <a-space size="small">
        <a-button size="small" :loading="loading" @click="load">刷新</a-button>
        <a-button type="primary" size="small" @click="openNew">新建巡检计划</a-button>
      </a-space>
    </div>

    <a-table
      :data="plans"
      :loading="loading"
      :pagination="{ pageSize: 10 }"
      size="small"
      :bordered="{ wrapper: true, cell: false }"
    >
      <template #columns>
        <a-table-column title="计划编码 / 名称" :width="220">
          <template #cell="{ record }">
            <div class="plan-mono" style="font-weight: 600">{{ record.planCode }}</div>
            <div class="plan-sub">{{ record.planName }}</div>
          </template>
        </a-table-column>
        <a-table-column title="巡检范围" :width="145">
          <template #cell="{ record }">
            <a-tag size="small" color="arcoblue">{{ scopeLabel(record.scopeType) }}</a-tag>
            <code class="plan-mono" style="margin-left: 4px">{{ record.scopeValue }}</code>
          </template>
        </a-table-column>
        <a-table-column title="Cron 调度表达式" :width="145">
          <template #cell="{ record }">
            <code class="plan-mono">{{ record.cronExpr }}</code>
          </template>
        </a-table-column>
        <a-table-column title="日期偏移 / 静默" :width="130">
          <template #cell="{ record }">
            <span class="plan-mono">T{{ record.bizDateOffset >= 0 ? '+' : '' }}{{ record.bizDateOffset }}</span>
            <span class="plan-sub" style="margin-left: 6px">{{ record.silenceMinutes }}m</span>
          </template>
        </a-table-column>
        <a-table-column title="启用" :width="70">
          <template #cell="{ record }">
            <a-switch
              size="small"
              :model-value="record.enabled !== false"
              @change="(val) => onToggle(record.id, Boolean(val))"
            />
          </template>
        </a-table-column>
        <a-table-column title="最近巡检状态 / 摘要" :ellipsis="true" :tooltip="true">
          <template #cell="{ record }">
            <a-tag v-if="record.lastStatus" size="small" :color="statusColor(record.lastStatus)" style="margin-right: 6px">
              {{ record.lastStatus }}
            </a-tag>
            <span class="plan-sub">{{ record.lastSummary || '尚未执行' }}</span>
          </template>
        </a-table-column>
        <a-table-column title="最近执行时间" data-index="lastRunAt" :width="155" />
        <a-table-column title="操作" :width="200" fixed="right">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-button
                size="mini"
                type="outline"
                :loading="runningId === record.id"
                @click="onRunNow(record)"
              >
                立即巡检
              </a-button>
              <a-button size="mini" @click="openEdit(record)">编辑</a-button>
              <a-popconfirm content="确认删除该巡检计划？" @ok="onDelete(record.id)">
                <a-button size="mini" status="danger">删除</a-button>
              </a-popconfirm>
            </a-space>
          </template>
        </a-table-column>
      </template>
    </a-table>

    <a-modal
      v-model:visible="modalVisible"
      :title="editingId ? '编辑质量巡检计划' : '新建质量巡检计划'"
      :ok-loading="saving"
      width="560px"
      @ok="onSave"
    >
      <a-form :model="form" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="计划编码" required>
              <a-input v-model="form.planCode" :disabled="!!editingId" placeholder="如 plan_dwd_daily" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="计划名称" required>
              <a-input v-model="form.planName" placeholder="如 DWD 每日凌晨质量巡检" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="10">
            <a-form-item label="巡检范围类型">
              <a-select v-model="form.scopeType">
                <a-option value="LAYER">按数仓分层 (LAYER)</a-option>
                <a-option value="TABLE">按指定资产表 (TABLE)</a-option>
                <a-option value="ALL">全库启用规则 (ALL)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="14">
            <a-form-item label="范围目标值">
              <a-select v-if="form.scopeType === 'LAYER'" v-model="form.scopeValue">
                <a-option value="ODS">ODS 贴源层</a-option>
                <a-option value="DWD">DWD 明细层</a-option>
                <a-option value="DWS">DWS 汇总层</a-option>
                <a-option value="ADS">ADS 应用层</a-option>
                <a-option value="DIM">DIM 维度层</a-option>
              </a-select>
              <a-select v-else-if="form.scopeType === 'TABLE'" v-model="form.scopeValue" allow-search>
                <a-option v-for="t in tableOptions" :key="t.id" :value="String(t.id)">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>
              <a-input v-else model-value="*" disabled />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="Quartz Cron 表达式" required>
              <a-input v-model="form.cronExpr" placeholder="0 0 3 * * ?" />
              <template #extra>
                <a-space size="mini" style="margin-top: 4px">
                  <a-link @click="form.cronExpr = '0 0 3 * * ?'">每日 03:00</a-link>
                  <a-link @click="form.cronExpr = '0 0 * * * ?'">每小时</a-link>
                  <a-link @click="form.cronExpr = '0 */30 * * * ?'">每 30 分钟</a-link>
                </a-space>
              </template>
            </a-form-item>
          </a-col>
          <a-col :span="5">
            <a-form-item label="业务日偏移">
              <a-input-number v-model="form.bizDateOffset" :min="-30" :max="1" />
            </a-form-item>
          </a-col>
          <a-col :span="5">
            <a-form-item label="静默(分钟)">
              <a-input-number v-model="form.silenceMinutes" :min="0" :max="1440" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="统一告警通道（可选）">
              <a-select v-model="form.alertChannelCode" allow-clear placeholder="默认走全部启用通道">
                <a-option v-for="c in channels" :key="c.channel_code" :value="c.channel_code">
                  {{ c.channel_name }} ({{ c.channel_type }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="责任人">
              <a-input v-model="form.owner" placeholder="data_team" />
            </a-form-item>
          </a-col>
        </a-row>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

defineProps<{
  tableOptions: Array<{ id: number; layer: string; fullName: string }>;
}>();

const loading = ref(false);
const saving = ref(false);
const runningId = ref<number | null>(null);
const plans = ref<any[]>([]);
const channels = ref<any[]>([]);

const modalVisible = ref(false);
const editingId = ref<number | null>(null);
const form = reactive({
  planCode: '',
  planName: '',
  scopeType: 'LAYER',
  scopeValue: 'DWD',
  cronExpr: '0 0 3 * * ?',
  bizDateOffset: 0,
  silenceMinutes: 30,
  alertChannelCode: '' as string | undefined,
  enabled: true,
  owner: 'data_team',
});

function scopeLabel(t?: string) {
  if (t === 'TABLE') return '单表';
  if (t === 'ALL') return '全库';
  return '分层';
}

function statusColor(st?: string) {
  if (st === 'PASSED') return 'green';
  if (st === 'WARN') return 'orange';
  return 'red';
}

async function load() {
  loading.value = true;
  try {
    const [pRes, cRes] = await Promise.all([
      dmpApi.listDqcPlans(),
      dmpApi.listAlertChannels().catch(() => ({ items: [] })),
    ]);
    plans.value = pRes.items || [];
    channels.value = cRes.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载巡检计划失败');
  } finally {
    loading.value = false;
  }
}

function openNew() {
  editingId.value = null;
  Object.assign(form, {
    planCode: `plan_dqc_${Date.now().toString().slice(-4)}`,
    planName: '',
    scopeType: 'LAYER',
    scopeValue: 'DWD',
    cronExpr: '0 0 3 * * ?',
    bizDateOffset: 0,
    silenceMinutes: 30,
    alertChannelCode: undefined,
    enabled: true,
    owner: 'data_team',
  });
  modalVisible.value = true;
}

function openEdit(rec: any) {
  editingId.value = rec.id;
  Object.assign(form, {
    planCode: rec.planCode,
    planName: rec.planName,
    scopeType: rec.scopeType || 'LAYER',
    scopeValue: rec.scopeValue || 'DWD',
    cronExpr: rec.cronExpr || '0 0 3 * * ?',
    bizDateOffset: rec.bizDateOffset ?? 0,
    silenceMinutes: rec.silenceMinutes ?? 30,
    alertChannelCode: rec.alertChannelCode || undefined,
    enabled: rec.enabled !== false,
    owner: rec.owner || 'data_team',
  });
  modalVisible.value = true;
}

async function onSave() {
  saving.value = true;
  try {
    const payload = { ...form, scopeValue: form.scopeType === 'ALL' ? '*' : form.scopeValue };
    if (editingId.value) {
      await dmpApi.updateDqcPlan(editingId.value, payload);
      Message.success('巡检计划已更新并同步至 Quartz');
    } else {
      await dmpApi.createDqcPlan(payload);
      Message.success('巡检计划已创建并注册至 Quartz');
    }
    modalVisible.value = false;
    await load();
  } catch (e: any) {
    Message.error(e.message || '保存巡检计划失败');
  } finally {
    saving.value = false;
  }
}

async function onToggle(id: number, enabled: boolean) {
  try {
    await dmpApi.toggleDqcPlan(id, enabled);
    Message.success(enabled ? '已启用定时巡检' : '已暂停定时巡检');
    await load();
  } catch (e: any) {
    Message.error(e.message || '切换状态失败');
  }
}

async function onDelete(id: number) {
  try {
    await dmpApi.deleteDqcPlan(id);
    Message.success('已删除巡检计划');
    await load();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

async function onRunNow(rec: any) {
  runningId.value = rec.id;
  try {
    const res = await dmpApi.runDqcPlanNow(rec.id);
    if (res.status === 'PASSED') {
      Message.success(res.summary);
    } else {
      Message.warning(res.summary);
    }
    await load();
  } catch (e: any) {
    Message.error(e.message || '执行巡检计划失败');
  } finally {
    runningId.value = null;
  }
}

onMounted(load);
defineExpose({ refresh: load });
</script>

<style scoped>
.plan-wrap { margin-top: 8px; }
.plan-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.plan-sub { font-size: 12px; color: var(--dmp-text-secondary); }
.plan-mono { font-family: ui-monospace, monospace; font-size: 12px; }
</style>
