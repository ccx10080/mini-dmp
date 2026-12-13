<template>
  <a-drawer
    :visible="visible"
    width="min(640px, 95vw)"
    :title="dashboard ? `订阅推送与权限控制 · ${dashboard.name}` : '订阅推送与权限控制'"
    :footer="false"
    unmount-on-close
    @cancel="emit('close')"
  >
    <a-tabs v-model:active-key="activeTab" size="small">
      <!-- Tab 1：定时订阅推送 -->
      <a-tab-pane key="subscriptions" title="定时订阅推送">
        <div class="sub-pane">
          <div class="sub-form-card">
            <div class="sub-section-title">新建 / 编辑订阅计划</div>
            <a-form :model="form" layout="vertical" size="small">
              <a-row :gutter="10">
                <a-col :span="12">
                  <a-form-item label="订阅名称" required>
                    <a-input v-model="form.subName" placeholder="例如：每日经营晨报推送" />
                  </a-form-item>
                </a-col>
                <a-col :span="12">
                  <a-form-item label="推送通道（飞书 / 钉钉 / Webhook）" required>
                    <a-select v-model="form.channelCode" placeholder="选择已配置告警通道">
                      <a-option
                        v-for="ch in channels"
                        :key="ch.channel_code"
                        :value="ch.channel_code"
                      >
                        {{ ch.channel_name }} ({{ ch.channel_type }})
                      </a-option>
                    </a-select>
                  </a-form-item>
                </a-col>
              </a-row>

              <a-row :gutter="10">
                <a-col :span="12">
                  <a-form-item label="调度 Cron 表达式">
                    <a-select v-model="form.cronExpression" allow-create>
                      <a-option value="0 0 9 * * ?">每日 09:00（0 0 9 * * ?）</a-option>
                      <a-option value="0 30 8 * * ?">每日 08:30（0 30 8 * * ?）</a-option>
                      <a-option value="0 0 9 ? * MON">每周一 09:00（0 0 9 ? * MON）</a-option>
                      <a-option value="0 0 * * * ?">每小时整点（0 0 * * * ?）</a-option>
                    </a-select>
                  </a-form-item>
                </a-col>
                <a-col :span="6">
                  <a-form-item label="数据权限视角">
                    <a-select v-model="form.viewerRole">
                      <a-option v-for="r in ROLE_OPTIONS" :key="r.value" :value="r.value">
                        {{ r.label }}
                      </a-option>
                    </a-select>
                  </a-form-item>
                </a-col>
                <a-col :span="6">
                  <a-form-item label="触发策略">
                    <a-select v-model="form.notifyMode">
                      <a-option value="ALWAYS">按时必推</a-option>
                      <a-option value="ALERT_ONLY">仅预警时推</a-option>
                    </a-select>
                  </a-form-item>
                </a-col>
              </a-row>

              <div class="sub-form-actions">
                <a-button size="small" type="primary" :loading="savingSub" @click="saveSub">
                  保存订阅计划
                </a-button>
                <a-button size="small" @click="loadAll">刷新列表</a-button>
              </div>
            </a-form>
          </div>

          <div class="sub-section-title" style="margin-top: 12px">
            当前看板已配置订阅（{{ subscriptions.length }}）
          </div>
          <a-table
            :data="subscriptions"
            :loading="loadingSubs"
            :pagination="false"
            size="small"
            :bordered="{ cell: true }"
            row-key="subId"
          >
            <template #columns>
              <a-table-column title="订阅名称" data-index="subName" :ellipsis="true" :tooltip="true" />
              <a-table-column title="Cron / 策略" :width="138">
                <template #cell="{ record }">
                  <div style="font-size: 11.5px; font-family: ui-monospace, monospace">
                    {{ record.cronExpression }}
                  </div>
                  <a-tag size="small" :color="record.notifyMode === 'ALERT_ONLY' ? 'orangered' : 'arcoblue'" bordered>
                    {{ record.notifyMode === 'ALERT_ONLY' ? '仅预警推送' : '定时必推' }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="视角" data-index="viewerRole" :width="96" />
              <a-table-column title="启用" :width="62">
                <template #cell="{ record }">
                  <a-switch
                    size="small"
                    :model-value="record.enabled"
                    @change="(v: any) => toggleSub(record.subId, Boolean(v))"
                  />
                </template>
              </a-table-column>
              <a-table-column title="操作" :width="120">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button
                      size="mini"
                      type="text"
                      :loading="triggeringId === record.subId"
                      @click="triggerNow(record.subId)"
                    >
                      立即推送
                    </a-button>
                    <a-popconfirm content="确定删除该订阅？" @ok="deleteSub(record.subId)">
                      <a-button size="mini" type="text" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>

          <div class="sub-section-title" style="margin-top: 14px">
            最近推送审计记录（{{ pushLogs.length }}）
          </div>
          <a-table
            :data="pushLogs"
            :pagination="false"
            size="small"
            :bordered="{ cell: true }"
            :scroll="{ y: 180 }"
          >
            <template #columns>
              <a-table-column title="时间" data-index="sentAt" :width="150" />
              <a-table-column title="通道" data-index="channelCode" :width="120" :ellipsis="true" />
              <a-table-column title="状态" :width="84">
                <template #cell="{ record }">
                  <a-tag
                    size="small"
                    :color="record.status === 'SENT' ? 'green' : record.status === 'DRY_RUN' ? 'arcoblue' : 'red'"
                    bordered
                  >
                    {{ record.status }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="返回摘要" data-index="message" :ellipsis="true" :tooltip="true" />
            </template>
          </a-table>
        </div>
      </a-tab-pane>

      <!-- Tab 2：权限与行级访问控制（RLS） -->
      <a-tab-pane key="access" title="权限与行级隔离 (RLS)">
        <div class="sub-pane">
          <div class="sub-form-card">
            <div class="sub-section-title">看板访问控制策略</div>
            <a-form :model="policyForm" layout="vertical" size="small">
              <a-form-item label="公开只读短链访问（#/dashboards?d=短码）">
                <a-switch
                  :model-value="policyForm.allowPublicLink"
                  @update:model-value="(v: any) => (policyForm.allowPublicLink = Boolean(v))"
                />
                <span class="policy-hint">
                  {{ policyForm.allowPublicLink ? '已允许通过只读短链分享查看' : '已关闭公开短链，仅授权角色可访问' }}
                </span>
              </a-form-item>

              <a-form-item label="允许访问的角色白名单（留空表示全部角色可访问）">
                <a-select
                  v-model="policyForm.allowedRoles"
                  multiple
                  allow-clear
                  placeholder="全部角色可访问"
                >
                  <a-option v-for="r in ROLE_OPTIONS" :key="r.value" :value="r.value">
                    {{ r.label }} ({{ r.value }})
                  </a-option>
                </a-select>
              </a-form-item>

              <a-button size="small" type="primary" @click="saveAccessPolicy">
                应用访问策略（需保存看板生效）
              </a-button>
            </a-form>
          </div>

          <div class="sub-section-title" style="margin-top: 14px">
            当前平台语义层行级权限（RLS）策略一览（{{ rlsPolicies.length }}）
          </div>
          <div class="rls-tip">
            在看板顶部工具栏切换「权限视角」后，所有自助分析图表、KPI、透视表、穿透明细与电子表格都会自动透传
            <code>X-User-Role</code>，由语义引擎动态注入行级过滤条件。
          </div>
          <a-table
            :data="rlsPolicies"
            :pagination="false"
            size="small"
            :bordered="{ cell: true }"
            :scroll="{ y: 220 }"
          >
            <template #columns>
              <a-table-column title="语义模型" data-index="model_code" :width="130" />
              <a-table-column title="角色" data-index="role_name" :width="110" />
              <a-table-column title="行级过滤表达式" data-index="filter_expr" :ellipsis="true" :tooltip="true" />
            </template>
          </a-table>
        </div>
      </a-tab-pane>
    </a-tabs>
  </a-drawer>
</template>

<script setup lang="ts">
import { reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../../api/client';
import type {
  AlertEvaluationResult,
  DashboardAccessPolicy,
  DashboardPushLogItem,
  DashboardSchema,
  DashboardSubscriptionItem,
} from '../core/types';

const ROLE_OPTIONS = [
  { value: 'admin', label: '管理员（全量）' },
  { value: 'east_manager', label: '华东大区经理 (RLS)' },
  { value: 'south_manager', label: '华南大区经理 (RLS)' },
  { value: 'analyst', label: '数据分析师' },
  { value: 'viewer', label: '只读访客' },
];

const props = defineProps<{
  visible: boolean;
  dashboard: DashboardSchema | null;
  alerts: AlertEvaluationResult[];
}>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'update-access-policy', policy: DashboardAccessPolicy): void;
}>();

const activeTab = ref('subscriptions');
const loadingSubs = ref(false);
const savingSub = ref(false);
const triggeringId = ref('');

const channels = ref<any[]>([]);
const subscriptions = ref<DashboardSubscriptionItem[]>([]);
const pushLogs = ref<DashboardPushLogItem[]>([]);
const rlsPolicies = ref<any[]>([]);

const form = reactive({
  subName: '',
  channelCode: '',
  cronExpression: '0 0 9 * * ?',
  viewerRole: 'admin',
  notifyMode: 'ALWAYS' as 'ALWAYS' | 'ALERT_ONLY',
});

const policyForm = reactive<{ allowPublicLink: boolean; allowedRoles: string[] }>({
  allowPublicLink: true,
  allowedRoles: [],
});

async function loadAll() {
  const dash = props.dashboard;
  if (!dash) return;
  loadingSubs.value = true;
  try {
    const [chRes, subRes, logRes, rlsRes] = await Promise.all([
      dmpApi.listAlertChannels().catch(() => ({ items: [] })),
      dmpApi.listDashboardSubscriptions(dash.id).catch(() => ({ items: [] })),
      dmpApi.listDashboardPushLogs(dash.id, 20).catch(() => ({ items: [] })),
      dmpApi.listRlsPolicies().catch(() => ({ items: [] })),
    ]);
    channels.value = chRes.items || [];
    subscriptions.value = subRes.items || [];
    pushLogs.value = logRes.items || [];
    rlsPolicies.value = rlsRes.items || [];
    if (!form.channelCode && channels.value.length) {
      form.channelCode = channels.value[0].channel_code;
    }
    if (!form.subName) {
      form.subName = `${dash.name} · 每日推送`;
    }
  } finally {
    loadingSubs.value = false;
  }
}

watch(
  () => [props.visible, props.dashboard?.id],
  () => {
    if (props.visible && props.dashboard) {
      policyForm.allowPublicLink = props.dashboard.accessPolicy?.allowPublicLink !== false;
      policyForm.allowedRoles = [...(props.dashboard.accessPolicy?.allowedRoles || [])];
      form.subName = `${props.dashboard.name} · 每日推送`;
      loadAll();
    }
  }
);

async function saveSub() {
  if (!props.dashboard) return;
  if (!form.subName.trim() || !form.channelCode) {
    Message.warning('请填写订阅名称并选择推送通道');
    return;
  }
  savingSub.value = true;
  try {
    await dmpApi.saveDashboardSubscription({
      subName: form.subName.trim(),
      dashboardId: props.dashboard.id,
      cronExpression: form.cronExpression.trim() || '0 0 9 * * ?',
      channelCode: form.channelCode,
      viewerRole: form.viewerRole || 'admin',
      notifyMode: form.notifyMode,
      enabled: true,
    });
    Message.success('已保存看板订阅计划');
    await loadAll();
  } catch (e: any) {
    Message.error(e?.message || '保存订阅失败');
  } finally {
    savingSub.value = false;
  }
}

async function toggleSub(subId: string, enabled: boolean) {
  try {
    await dmpApi.toggleDashboardSubscription(subId, enabled);
    await loadAll();
  } catch (e: any) {
    Message.error(e?.message || '更新状态失败');
  }
}

async function triggerNow(subId: string) {
  triggeringId.value = subId;
  try {
    const alertSummary = props.alerts.length
      ? props.alerts.map((a) => `${a.widgetTitle}: ${a.summary}`).join('；')
      : '';
    const res = await dmpApi.triggerDashboardSubscription(subId, alertSummary);
    Message.success(`推送完成 (${res.status})：${res.message}`);
    await loadAll();
  } catch (e: any) {
    Message.error(e?.message || '触发推送失败');
  } finally {
    triggeringId.value = '';
  }
}

async function deleteSub(subId: string) {
  try {
    await dmpApi.deleteDashboardSubscription(subId);
    Message.success('已删除订阅');
    await loadAll();
  } catch (e: any) {
    Message.error(e?.message || '删除失败');
  }
}

function saveAccessPolicy() {
  emit('update-access-policy', {
    allowPublicLink: policyForm.allowPublicLink,
    allowedRoles: [...policyForm.allowedRoles],
  });
  Message.success('已更新看板访问控制策略，点击顶部「保存看板」持久化生效');
}
</script>

<style scoped>
.sub-pane {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.sub-form-card {
  padding: 12px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle, #f7f8fa);
  border: 1px solid var(--dmp-border, #e5e6eb);
}
.sub-section-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--dmp-text, #1d2129);
  margin-bottom: 6px;
}
.sub-form-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.policy-hint {
  margin-left: 10px;
  font-size: 12px;
  color: var(--dmp-text-secondary, #4e5969);
}
.rls-tip {
  font-size: 12px;
  color: var(--dmp-text-secondary, #4e5969);
  margin-bottom: 4px;
  line-height: 1.5;
}
</style>
