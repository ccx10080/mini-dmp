<template>
  <a-drawer
    :visible="visible"
    title="报表审计日志与 SPI 插件生态"
    width="680px"
    :footer="false"
    @cancel="$emit('update:visible', false)"
  >
    <a-tabs v-model:active-key="activeTab" size="small">
      <a-tab-pane key="audit" title="执行审计日志">
        <div class="ap-toolbar">
          <span class="ap-sub">当前报表：<strong>{{ reportName || reportId }}</strong>（最近 30 条渲染/导出记录）</span>
          <a-button size="mini" :loading="loadingAudit" @click="loadAuditLogs">刷新</a-button>
        </div>
        <a-table
          :data="auditLogs"
          :loading="loadingAudit"
          size="small"
          :pagination="{ pageSize: 10 }"
          :bordered="{ cell: true }"
        >
          <template #columns>
            <a-table-column title="时间" data-index="createdAt" :width="155" />
            <a-table-column title="访问模式" data-index="accessMode" :width="125">
              <template #cell="{ record }">
                <a-tag
                  size="small"
                  :color="
                    String(record.accessMode || '').includes('PDF')
                      ? 'orangered'
                      : String(record.accessMode || '').includes('XLSX')
                      ? 'green'
                      : 'arcoblue'
                  "
                >
                  {{ record.accessMode }}
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="查看人 / 角色" :width="135">
              <template #cell="{ record }">
                {{ record.viewerUserId }} ({{ record.viewerRole }})
              </template>
            </a-table-column>
            <a-table-column title="行数" data-index="rowCount" :width="65" />
            <a-table-column title="耗时(ms)" data-index="durationMs" :width="75" />
            <a-table-column title="状态" data-index="status" :width="75">
              <template #cell="{ record }">
                <a-tag size="small" :color="record.status === 'SUCCESS' ? 'green' : 'red'">
                  {{ record.status }}
                </a-tag>
              </template>
            </a-table-column>
          </template>
        </a-table>
      </a-tab-pane>

      <a-tab-pane key="plugins" title="已加载 SPI 插件">
        <a-spin :loading="loadingPlugins" style="width: 100%">
          <div class="ap-plugin-grid">
            <div class="ap-plugin-card">
              <div class="ap-plugin-title">数据集提供者 (DatasetProvider)</div>
              <a-space wrap>
                <a-tag v-for="p in plugins.datasetProviders" :key="p" color="arcoblue">{{ p }}</a-tag>
              </a-space>
            </div>
            <div class="ap-plugin-card">
              <div class="ap-plugin-title">导出渲染器 (ExportRenderer)</div>
              <a-space wrap>
                <a-tag v-for="e in plugins.exportRenderers" :key="e" color="green">{{ e }}</a-tag>
              </a-space>
            </div>
            <div class="ap-plugin-card">
              <div class="ap-plugin-title">单元格控件 (CellWidgetPlugin)</div>
              <a-space wrap>
                <a-tag v-for="w in plugins.cellWidgets" :key="w" color="purple">{{ w }}</a-tag>
              </a-space>
            </div>
          </div>

          <div class="ap-func-title">已注册内置公式函数 ({{ plugins.functions.length }})</div>
          <a-table
            :data="plugins.functions"
            size="small"
            :pagination="false"
            :bordered="{ cell: true }"
          >
            <template #columns>
              <a-table-column title="函数名" data-index="name" :width="140">
                <template #cell="{ record }">
                  <code>{{ record.name }}</code>
                </template>
              </a-table-column>
              <a-table-column title="说明" data-index="description" />
            </template>
          </a-table>
        </a-spin>
      </a-tab-pane>
    </a-tabs>
  </a-drawer>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const props = defineProps<{
  visible: boolean;
  reportId: string;
  reportName?: string;
}>();

defineEmits<{
  (e: 'update:visible', v: boolean): void;
}>();

const activeTab = ref('audit');
const loadingAudit = ref(false);
const loadingPlugins = ref(false);
const auditLogs = ref<any[]>([]);
const plugins = ref<{
  datasetProviders: string[];
  exportRenderers: string[];
  cellWidgets: string[];
  functions: Array<{ name: string; description: string }>;
}>({
  datasetProviders: [],
  exportRenderers: [],
  cellWidgets: [],
  functions: [],
});

async function loadAuditLogs() {
  if (!props.reportId) return;
  loadingAudit.value = true;
  try {
    const res = await dmpApi.listReportAuditLogs(props.reportId, 30);
    auditLogs.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载审计日志失败');
  } finally {
    loadingAudit.value = false;
  }
}

async function loadPlugins() {
  loadingPlugins.value = true;
  try {
    plugins.value = await dmpApi.listReportPlugins();
  } catch (e: any) {
    Message.error(e.message || '加载 SPI 插件清单失败');
  } finally {
    loadingPlugins.value = false;
  }
}

watch(
  () => props.visible,
  (v) => {
    if (v) {
      loadAuditLogs();
      loadPlugins();
    }
  }
);
</script>

<style scoped>
.ap-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.ap-sub {
  font-size: 12.5px;
  color: var(--color-text-2);
}
.ap-plugin-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 10px;
  margin-bottom: 14px;
}
.ap-plugin-card {
  padding: 10px 12px;
  border: 1px solid var(--color-border-2);
  border-radius: 6px;
  background: var(--color-fill-1);
}
.ap-plugin-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text-1);
  margin-bottom: 8px;
}
.ap-func-title {
  font-size: 12.5px;
  font-weight: 600;
  margin-bottom: 8px;
  color: var(--color-text-1);
}
</style>
