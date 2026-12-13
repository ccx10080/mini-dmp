<template>
  <a-drawer
    :visible="visible"
    :width="780"
    :title="`定时推送订阅 · ${reportName || reportId || ''}`"
    :footer="false"
    @cancel="$emit('update:visible', false)"
  >
    <a-tabs v-model:active-key="activeTab" size="small">
      <!-- Tab 1: 订阅计划 -->
      <a-tab-pane key="plans" title="订阅计划">
        <div class="sub-shell">
          <div class="sub-form-card">
            <div class="sub-form-head">
              <span>{{ form.subId ? '编辑订阅计划' : '新建定时推送计划' }}</span>
              <a-button v-if="form.subId" size="mini" type="text" @click="resetForm">取消编辑</a-button>
            </div>

            <div class="sub-form-grid">
              <div class="sub-field">
                <label>订阅名称</label>
                <a-input v-model="form.subName" size="small" placeholder="如：华东经营日报（每日早8:30）" />
              </div>

              <div class="sub-field">
                <label>导出附件格式</label>
                <a-radio-group v-model="form.exportFormat" type="button" size="small">
                  <a-radio value="XLSX">Excel (.xlsx)</a-radio>
                  <a-radio value="PDF">分页 PDF</a-radio>
                </a-radio-group>
              </div>

              <div class="sub-field sub-field-full">
                <label>Quartz Cron 表达式</label>
                <div class="sub-cron-row">
                  <a-input v-model="form.cronExpression" size="small" placeholder="如 0 30 8 * * ?" style="flex: 1" />
                  <a-space size="mini" wrap>
                    <a-button size="mini" @click="form.cronExpression = '0 30 8 * * ?'">每天 08:30</a-button>
                    <a-button size="mini" @click="form.cronExpression = '0 0 9 ? * MON'">每周一 09:00</a-button>
                    <a-button size="mini" @click="form.cronExpression = '0 0 9 1 * ?'">每月1日 09:00</a-button>
                  </a-space>
                </div>
              </div>

              <div class="sub-field">
                <label>推送通道（复用飞书 / 钉钉 / Webhook）</label>
                <a-select v-model="form.channelCode" size="small" placeholder="选择推送通道">
                  <a-option v-for="ch in channels" :key="ch.channel_code" :value="ch.channel_code">
                    {{ ch.channel_name }} ({{ ch.channel_type }})
                  </a-option>
                </a-select>
              </div>

              <div class="sub-field">
                <label>渲染权限视角（RLS / CLS）</label>
                <a-select v-model="form.viewerRole" size="small">
                  <a-option value="admin">管理员（全量权限）</a-option>
                  <a-option value="analyst">分析师（标准脱敏）</a-option>
                  <a-option value="regional_manager">大区经理（华东 RLS）</a-option>
                </a-select>
              </div>
            </div>

            <div class="sub-form-footer">
              <a-space size="small">
                <a-switch v-model="form.enabled" size="small" />
                <span class="sub-hint">保存后立即启用 Quartz 定时调度</span>
              </a-space>
              <a-button type="primary" size="small" :loading="saving" :disabled="!reportId" @click="handleSave">
                <template #icon><icon-save /></template>
                {{ form.subId ? '更新计划' : '创建订阅' }}
              </a-button>
            </div>
          </div>

          <!-- 订阅列表 -->
          <div class="sub-list-head">
            <span>当前报表订阅（{{ subscriptions.length }}）</span>
            <a-button size="mini" :loading="loading" @click="loadAll">
              <template #icon><icon-refresh /></template>
              刷新
            </a-button>
          </div>

          <a-spin :loading="loading" style="width: 100%">
            <a-empty v-if="!loading && subscriptions.length === 0" description="暂无定时推送订阅" />
            <div v-else class="sub-list">
              <div v-for="sub in subscriptions" :key="sub.subId" class="sub-card">
                <div class="sub-card-top">
                  <div class="sub-card-title">
                    <strong>{{ sub.subName }}</strong>
                    <a-tag :color="sub.exportFormat === 'PDF' ? 'orangered' : 'arcoblue'" size="small">
                      {{ sub.exportFormat }}
                    </a-tag>
                    <a-tag v-if="sub.lastStatus" :color="pushStatusColor(sub.lastStatus)" size="small">
                      {{ sub.lastStatus }}
                    </a-tag>
                  </div>
                  <a-space size="mini">
                    <a-switch
                      :model-value="!!sub.enabled"
                      size="small"
                      @change="(val: any) => handleToggle(sub, !!val)"
                    />
                    <a-button
                      size="mini"
                      type="outline"
                      :loading="triggeringId === sub.subId"
                      @click="handleTriggerNow(sub)"
                    >
                      <template #icon><icon-send /></template>
                      立即推送
                    </a-button>
                    <a-button size="mini" type="text" @click="editSub(sub)">编辑</a-button>
                    <a-popconfirm content="确定删除该定时推送订阅？" @ok="handleDelete(sub.subId)">
                      <a-button size="mini" type="text" status="danger">
                        <template #icon><icon-delete /></template>
                      </a-button>
                    </a-popconfirm>
                  </a-space>
                </div>

                <div class="sub-card-meta">
                  <span>Cron：<code>{{ sub.cronExpression }}</code></span>
                  <span>通道：<code>{{ sub.channelCode }}</code></span>
                  <span>角色：{{ sub.viewerRole || 'admin' }}</span>
                  <span>下次触发：{{ formatTime(sub.nextFireTime) }}</span>
                  <span v-if="sub.lastRunAt">上次执行：{{ formatTime(sub.lastRunAt) }}</span>
                </div>
                <div v-if="sub.lastMessage" class="sub-card-msg">{{ sub.lastMessage }}</div>
              </div>
            </div>
          </a-spin>
        </div>
      </a-tab-pane>

      <!-- Tab 2: 推送历史 -->
      <a-tab-pane key="logs" :title="`推送记录 (${pushLogs.length})`">
        <div class="sub-shell">
          <div class="sub-list-head">
            <span>最近推送与附件归档记录</span>
            <a-button size="mini" :loading="loadingLogs" @click="loadPushLogs">
              <template #icon><icon-refresh /></template>
              刷新
            </a-button>
          </div>

          <a-spin :loading="loadingLogs" style="width: 100%">
            <a-empty v-if="!loadingLogs && pushLogs.length === 0" description="暂无推送记录，可点击订阅卡片的「立即推送」触发验证" />
            <div v-else class="sub-list">
              <div v-for="log in pushLogs" :key="log.id" class="sub-card">
                <div class="sub-card-top">
                  <div class="sub-card-title">
                    <a-tag :color="pushStatusColor(log.status)" size="small">{{ log.status }}</a-tag>
                    <strong>{{ log.subName || log.subId }}</strong>
                    <a-tag size="small" color="gray">{{ log.triggerType === 'MANUAL' ? '手动触发' : '定时调度' }}</a-tag>
                    <a-tag :color="log.exportFormat === 'PDF' ? 'orangered' : 'arcoblue'" size="small">
                      {{ log.exportFormat }}
                    </a-tag>
                  </div>
                  <a
                    v-if="log.downloadUrl"
                    :href="log.downloadUrl"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="sub-dl-link"
                  >
                    <a-button size="mini" type="primary">
                      <template #icon><icon-download /></template>
                      下载附件
                    </a-button>
                  </a>
                </div>
                <div class="sub-card-meta">
                  <span>通道：<code>{{ log.channelCode }}</code></span>
                  <span>耗时：{{ log.durationMs || 0 }}ms</span>
                  <span>时间：{{ formatTime(log.pushedAt) }}</span>
                </div>
                <div v-if="log.message" class="sub-card-msg">{{ log.message }}</div>
              </div>
            </div>
          </a-spin>
        </div>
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
  reportId: string;
  reportName?: string;
  currentParams?: Record<string, any>;
}>();

defineEmits<{
  (e: 'update:visible', val: boolean): void;
}>();

const activeTab = ref('plans');
const loading = ref(false);
const loadingLogs = ref(false);
const saving = ref(false);
const triggeringId = ref('');

const channels = ref<any[]>([]);
const subscriptions = ref<any[]>([]);
const pushLogs = ref<any[]>([]);

const form = reactive({
  subId: '',
  subName: '',
  cronExpression: '0 30 8 * * ?',
  exportFormat: 'XLSX' as 'XLSX' | 'PDF',
  channelCode: 'alert_feishu_ops',
  viewerRole: 'admin',
  enabled: true,
});

function resetForm() {
  form.subId = '';
  form.subName = props.reportName ? `${props.reportName} · 定时推送` : '';
  form.cronExpression = '0 30 8 * * ?';
  form.exportFormat = 'XLSX';
  form.channelCode = channels.value[0]?.channel_code || 'alert_feishu_ops';
  form.viewerRole = 'admin';
  form.enabled = true;
}

function editSub(sub: any) {
  form.subId = sub.subId;
  form.subName = sub.subName || '';
  form.cronExpression = sub.cronExpression || '0 30 8 * * ?';
  form.exportFormat = sub.exportFormat === 'PDF' ? 'PDF' : 'XLSX';
  form.channelCode = sub.channelCode || 'alert_feishu_ops';
  form.viewerRole = sub.viewerRole || 'admin';
  form.enabled = !!sub.enabled;
}

async function loadChannels() {
  try {
    const res = await dmpApi.listAlertChannels();
    channels.value = res.items || [];
    if (!form.channelCode && channels.value.length > 0) {
      form.channelCode = channels.value[0].channel_code;
    }
  } catch {
    channels.value = [];
  }
}

async function loadSubscriptions() {
  if (!props.reportId) return;
  loading.value = true;
  try {
    const res = await dmpApi.listReportSubscriptions(props.reportId);
    subscriptions.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载定时订阅失败');
  } finally {
    loading.value = false;
  }
}

async function loadPushLogs() {
  if (!props.reportId) return;
  loadingLogs.value = true;
  try {
    const res = await dmpApi.listReportPushLogs({ reportId: props.reportId, limit: 30 });
    pushLogs.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载推送记录失败');
  } finally {
    loadingLogs.value = false;
  }
}

async function loadAll() {
  await Promise.all([loadChannels(), loadSubscriptions(), loadPushLogs()]);
}

async function handleSave() {
  if (!props.reportId) return;
  if (!form.subName.trim()) {
    Message.warning('请填写订阅名称');
    return;
  }
  if (!form.cronExpression.trim()) {
    Message.warning('请填写 Cron 表达式');
    return;
  }
  saving.value = true;
  try {
    await dmpApi.saveReportSubscription({
      subId: form.subId || undefined,
      subName: form.subName.trim(),
      reportId: props.reportId,
      cronExpression: form.cronExpression.trim(),
      exportFormat: form.exportFormat,
      channelCode: form.channelCode,
      viewerRole: form.viewerRole,
      params: props.currentParams || {},
      enabled: form.enabled,
    });
    Message.success(form.subId ? '订阅计划已更新' : '定时推送订阅已创建并注册至 Quartz');
    resetForm();
    await loadSubscriptions();
  } catch (e: any) {
    Message.error(e.message || '保存订阅失败');
  } finally {
    saving.value = false;
  }
}

async function handleToggle(sub: any, enabled: boolean) {
  try {
    await dmpApi.toggleReportSubscription(sub.subId, enabled);
    Message.success(enabled ? '已启用定时调度' : '已暂停定时调度');
    await loadSubscriptions();
  } catch (e: any) {
    Message.error(e.message || '切换状态失败');
  }
}

async function handleTriggerNow(sub: any) {
  triggeringId.value = sub.subId;
  try {
    const res = await dmpApi.triggerReportSubscription(sub.subId);
    Message.success(`推送完成 [${res.status}]：${res.message || ''}`);
    await Promise.all([loadSubscriptions(), loadPushLogs()]);
    activeTab.value = 'logs';
  } catch (e: any) {
    Message.error(e.message || '立即推送失败');
  } finally {
    triggeringId.value = '';
  }
}

async function handleDelete(subId: string) {
  try {
    await dmpApi.deleteReportSubscription(subId);
    Message.success('订阅已删除');
    if (form.subId === subId) resetForm();
    await loadSubscriptions();
  } catch (e: any) {
    Message.error(e.message || '删除订阅失败');
  }
}

function pushStatusColor(status: string) {
  if (status === 'SUCCESS') return 'green';
  if (status === 'DRY_RUN') return 'arcoblue';
  if (status === 'FAILED') return 'red';
  return 'orange';
}

function formatTime(val: any): string {
  if (!val) return '-';
  return String(val).replace('T', ' ').slice(0, 19);
}

watch(
  () => props.visible,
  async (val) => {
    if (val) {
      await loadAll();
      if (!form.subId) resetForm();
    }
  }
);
</script>

<style scoped>
.sub-shell {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.sub-form-card {
  padding: 12px;
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
  background: var(--color-fill-1);
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.sub-form-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-weight: 600;
  font-size: 13px;
  color: var(--color-text-1);
}
.sub-form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
.sub-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.sub-field-full {
  grid-column: 1 / -1;
}
.sub-field label {
  font-size: 12px;
  color: var(--color-text-2);
}
.sub-cron-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.sub-form-footer {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-top: 4px;
}
.sub-hint {
  font-size: 12px;
  color: var(--color-text-3);
}
.sub-list-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text-1);
}
.sub-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.sub-card {
  padding: 12px;
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
  background: var(--color-bg-2);
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.sub-card-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.sub-card-title {
  display: flex;
  align-items: center;
  gap: 6px;
}
.sub-card-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 12px;
  color: var(--color-text-3);
}
.sub-card-msg {
  font-size: 12px;
  color: var(--color-text-2);
  background: var(--color-fill-1);
  padding: 5px 8px;
  border-radius: 4px;
  word-break: break-all;
}
.sub-dl-link {
  text-decoration: none;
}
</style>
