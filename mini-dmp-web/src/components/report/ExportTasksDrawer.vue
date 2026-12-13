<template>
  <a-drawer
    :visible="visible"
    :width="720"
    title="异步大表导出任务中心"
    :footer="false"
    @cancel="$emit('update:visible', false)"
  >
    <div class="et-shell">
      <a-alert type="info" show-icon>
        大表导出提交至独立有界线程池（<code>dmp-report-async</code>）后台生成多 Sheet 工作簿或分页 PDF，不阻塞页面与主查询线程；产物保留 24 小时可随时下载。
      </a-alert>

      <div class="et-toolbar">
        <a-space size="small" wrap>
          <a-button
            type="primary"
            size="small"
            :loading="submittingFormat === 'XLSX'"
            :disabled="!reportId && !shortCode"
            @click="submitExport('XLSX')"
          >
            <template #icon><icon-cloud-download /></template>
            提交异步 .xlsx
          </a-button>
          <a-button
            size="small"
            :loading="submittingFormat === 'PDF'"
            :disabled="!reportId && !shortCode"
            @click="submitExport('PDF')"
          >
            <template #icon><icon-file-pdf /></template>
            提交异步 PDF
          </a-button>
          <a-button size="small" :loading="loading" @click="() => loadTasks()">
            <template #icon><icon-refresh /></template>
            刷新
          </a-button>
        </a-space>

        <a-space size="small">
          <a-switch v-model="onlyCurrentReport" size="small" @change="() => loadTasks()" />
          <span class="et-switch-label">仅看当前报表</span>
        </a-space>
      </div>

      <a-spin :loading="loading && tasks.length === 0" style="width: 100%">
        <a-empty v-if="!loading && tasks.length === 0" description="暂无异步导出任务，点击上方按钮即可后台生成" />

        <div v-else class="et-list">
          <div v-for="task in tasks" :key="task.taskId" class="et-card">
            <div class="et-card-head">
              <div class="et-card-title">
                <a-tag :color="task.format === 'PDF' ? 'orangered' : 'arcoblue'" size="small">
                  {{ task.format || 'XLSX' }}
                </a-tag>
                <span class="et-name">{{ task.reportName || task.reportId }}</span>
                <a-tag :color="statusColor(task.status)" size="small">
                  {{ statusLabel(task.status) }}
                </a-tag>
              </div>
              <a-space size="mini">
                <a
                  v-if="task.status === 'SUCCESS' && task.downloadUrl"
                  :href="task.downloadUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  class="et-dl-link"
                >
                  <a-button size="mini" type="primary">
                    <template #icon><icon-download /></template>
                    下载文件
                  </a-button>
                </a>
                <a-popconfirm content="确定删除该导出任务及本地产物文件？" @ok="removeTask(task.taskId)">
                  <a-button size="mini" type="text" status="danger">
                    <template #icon><icon-delete /></template>
                  </a-button>
                </a-popconfirm>
              </a-space>
            </div>

            <div class="et-progress-row">
              <a-progress
                :percent="Math.max(0, Math.min(1, Number(task.progress || 0) / 100))"
                :status="task.status === 'FAILED' ? 'danger' : task.status === 'SUCCESS' ? 'success' : 'normal'"
                size="small"
              />
            </div>

            <div class="et-meta">
              <span>任务号：<code>{{ task.taskId }}</code></span>
              <span v-if="task.totalRows || task.totalCols">
                规模：{{ task.totalRows || 0 }} 行 × {{ task.totalCols || 0 }} 列
              </span>
              <span v-if="task.fileSize">大小：{{ formatBytes(task.fileSize) }}</span>
              <span v-if="task.durationMs">耗时：{{ task.durationMs }}ms</span>
              <span>角色：{{ task.viewerRole || 'admin' }}</span>
              <span>创建：{{ formatTime(task.createdAt) }}</span>
            </div>

            <div v-if="task.status === 'FAILED' && task.errorMessage" class="et-error">
              失败原因：{{ task.errorMessage }}
            </div>
          </div>
        </div>
      </a-spin>
    </div>
  </a-drawer>
</template>

<script setup lang="ts">
import { onUnmounted, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const props = defineProps<{
  visible: boolean;
  reportId?: string;
  shortCode?: string;
  specOverride?: any;
  params?: Record<string, any>;
  roleHeaders?: Record<string, string>;
}>();

defineEmits<{
  (e: 'update:visible', val: boolean): void;
}>();

const loading = ref(false);
const submittingFormat = ref<string>('');
const onlyCurrentReport = ref(true);
const tasks = ref<any[]>([]);

let pollTimer: number | null = null;

function stopPolling() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer);
    pollTimer = null;
  }
}

function syncPolling() {
  const hasActive = tasks.value.some((t) => t.status === 'PENDING' || t.status === 'RUNNING');
  if (props.visible && hasActive) {
    if (pollTimer === null) {
      pollTimer = window.setInterval(() => {
        loadTasks(true);
      }, 2000);
    }
  } else {
    stopPolling();
  }
}

async function loadTasks(silent = false) {
  if (!silent) loading.value = true;
  try {
    const filterReportId = onlyCurrentReport.value && props.reportId ? props.reportId : undefined;
    const res = await dmpApi.listReportExports(filterReportId, 30);
    tasks.value = res.items || [];
    syncPolling();
  } catch (e: any) {
    if (!silent) Message.error(e.message || '加载导出任务失败');
  } finally {
    if (!silent) loading.value = false;
  }
}

async function submitExport(format: 'XLSX' | 'PDF') {
  submittingFormat.value = format;
  try {
    let created: any;
    if (props.shortCode) {
      created = await dmpApi.submitPublishedAsyncReportExport(
        props.shortCode,
        { format, params: props.params || {} },
        props.roleHeaders
      );
    } else if (props.reportId) {
      created = await dmpApi.submitAsyncReportExport(
        props.reportId,
        { format, specOverride: props.specOverride, params: props.params || {} },
        props.roleHeaders
      );
    }
    Message.success(`已提交异步 ${format} 导出任务 (${created?.taskId || ''})`);
    await loadTasks();
  } catch (e: any) {
    Message.error(e.message || '提交异步导出失败');
  } finally {
    submittingFormat.value = '';
  }
}

async function removeTask(taskId: string) {
  try {
    await dmpApi.deleteReportExport(taskId);
    Message.success('导出任务已删除');
    await loadTasks();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

function statusColor(status: string) {
  if (status === 'SUCCESS') return 'green';
  if (status === 'FAILED') return 'red';
  if (status === 'RUNNING') return 'arcoblue';
  return 'orange';
}

function statusLabel(status: string) {
  if (status === 'SUCCESS') return '已完成';
  if (status === 'FAILED') return '失败';
  if (status === 'RUNNING') return '生成中';
  return '排队中';
}

function formatBytes(bytes: number): string {
  const n = Number(bytes || 0);
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(2)} MB`;
}

function formatTime(val: any): string {
  if (!val) return '-';
  return String(val).replace('T', ' ').slice(0, 19);
}

watch(
  () => props.visible,
  (val) => {
    if (val) {
      loadTasks();
    } else {
      stopPolling();
    }
  }
);

onUnmounted(() => {
  stopPolling();
});
</script>

<style scoped>
.et-shell {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.et-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}
.et-switch-label {
  font-size: 12.5px;
  color: var(--color-text-2);
}
.et-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.et-card {
  padding: 12px;
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
  background: var(--color-bg-2);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.et-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.et-card-title {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.et-name {
  font-weight: 600;
  font-size: 13.5px;
  color: var(--color-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.et-dl-link {
  text-decoration: none;
}
.et-progress-row {
  padding: 0 2px;
}
.et-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 12px;
  color: var(--color-text-3);
}
.et-error {
  font-size: 12px;
  color: #f53f3f;
  background: #fff1f0;
  padding: 6px 8px;
  border-radius: 4px;
}
</style>
