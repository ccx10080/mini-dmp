<template>
  <a-drawer
    :visible="visible"
    :title="sampleData ? `坏数据抽样明细：${sampleData.ruleCode}` : '坏数据抽样明细'"
    :width="760"
    :footer="false"
    @cancel="emit('update:visible', false)"
  >
    <a-spin :loading="loading" style="width: 100%">
      <div v-if="sampleData" class="qs-wrap">
        <div class="qs-summary">
          <a-space wrap size="medium">
            <a-tag :color="sampleData.status === 'PASSED' ? 'green' : 'red'" bordered>
              {{ sampleData.status }}
            </a-tag>
            <span>实际值：<b>{{ sampleData.actualValue }}</b></span>
            <span>期望：<code>{{ sampleData.expectedDesc }}</code></span>
            <span>抽样行数：<b>{{ sampleData.sampleCount }}</b></span>
            <span>执行时间：{{ sampleData.executedAt }}</span>
          </a-space>
          <a-button
            v-if="sampleData.rows?.length"
            size="mini"
            type="outline"
            @click="exportCsv"
          >
            导出 CSV
          </a-button>
        </div>

        <a-alert
          v-if="sampleData.errorMessage"
          type="error"
          style="margin: 10px 0"
          :show-icon="true"
        >
          {{ sampleData.errorMessage }}
        </a-alert>

        <a-table
          v-if="sampleData.rows?.length"
          :data="sampleData.rows"
          :pagination="{ pageSize: 15 }"
          size="small"
          :bordered="{ wrapper: true, cell: true }"
          :scroll="{ x: '100%' }"
        >
          <template #columns>
            <a-table-column
              v-for="col in sampleData.columns"
              :key="col"
              :title="col"
              :data-index="col"
              :ellipsis="true"
              :tooltip="true"
            />
          </template>
        </a-table>
        <a-empty v-else description="该校验记录未留存异常明细行" />
      </div>
    </a-spin>
  </a-drawer>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const props = defineProps<{
  visible: boolean;
  logId: number | null;
}>();

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void;
}>();

const loading = ref(false);
const sampleData = ref<any>(null);

watch(
  () => [props.visible, props.logId] as const,
  async ([open, id]) => {
    if (!open || !id) return;
    loading.value = true;
    sampleData.value = null;
    try {
      sampleData.value = await dmpApi.getDqcLogSamples(id);
    } catch (e: any) {
      Message.error(e.message || '加载坏数据样本失败');
    } finally {
      loading.value = false;
    }
  }
);

function exportCsv() {
  if (!sampleData.value?.rows?.length) return;
  const cols: string[] = sampleData.value.columns || [];
  const escapeCell = (v: any) => {
    const s = v === null || v === undefined ? '' : String(v);
    return /[",\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
  };
  const lines = [
    cols.map(escapeCell).join(','),
    ...sampleData.value.rows.map((row: any) => cols.map((c) => escapeCell(row[c])).join(',')),
  ];
  const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `dqc_samples_${sampleData.value.ruleCode}_${sampleData.value.logId}.csv`;
  a.click();
  URL.revokeObjectURL(url);
}
</script>

<style scoped>
.qs-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
  font-size: 12px;
}
</style>
