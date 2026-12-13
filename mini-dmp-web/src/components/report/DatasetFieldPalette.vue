<template>
  <div :class="['dfp-shell', collapsed ? 'is-collapsed' : '']">
    <div class="dfp-header">
      <span v-if="!collapsed" class="dfp-title">数据集与字段</span>
      <div class="dfp-header-actions">
        <a-tooltip v-if="!collapsed" content="新增或编辑多数据集" position="top">
          <a-button size="mini" type="primary" @click="$emit('open-config')">
            <template #icon><icon-plus /></template>
            管理 ({{ datasets.length }})
          </a-button>
        </a-tooltip>
        <a-tooltip :content="collapsed ? '展开数据集与字段' : '收起面板'" position="right">
          <a-button size="mini" type="text" @click="collapsed = !collapsed">
            {{ collapsed ? '»' : '«' }}
          </a-button>
        </a-tooltip>
      </div>
    </div>

    <template v-if="!collapsed">
      <div class="dfp-search-bar">
        <a-input
          v-model="keyword"
          size="mini"
          allow-clear
          placeholder="搜索维度、指标或列名..."
        >
          <template #prefix><icon-search /></template>
        </a-input>
      </div>

      <div class="dfp-tip">拖拽字段到画布单元格，或双击填入当前格</div>

      <div class="dfp-body">
        <div v-if="!datasets.length" class="dfp-empty">
          <div>暂无数据集</div>
          <a-button size="mini" type="outline" style="margin-top: 8px" @click="$emit('open-config')">
            <template #icon><icon-plus /></template>
            添加数据集
          </a-button>
        </div>

        <div v-for="ds in datasets" :key="ds.id" class="dfp-ds-block">
          <div class="dfp-ds-head" @click="toggleDataset(ds.id)">
            <div class="dfp-ds-left">
              <span class="dfp-tree-arrow">{{ isExpanded(ds.id) ? '▾' : '▸' }}</span>
              <span class="dfp-ds-name" :title="`${ds.id} · ${ds.name}`">{{ ds.id }} · {{ ds.name }}</span>
            </div>
            <div class="dfp-ds-right" @click.stop>
              <a-tag size="small" :color="ds.provider === 'SEMANTIC' ? 'arcoblue' : 'purple'">
                {{ ds.provider === 'SEMANTIC' ? '语义' : 'SQL' }}
              </a-tag>
              <a-tooltip content="配置该数据集">
                <a-button size="mini" type="text" class="dfp-ds-edit" @click="$emit('open-config')">
                  <template #icon><icon-settings /></template>
                </a-button>
              </a-tooltip>
            </div>
          </div>

          <div v-if="isExpanded(ds.id)" class="dfp-ds-children">
            <!-- SEMANTIC 语义模型：维度 + 指标 -->
            <template v-if="ds.provider === 'SEMANTIC'">
              <template v-if="filteredDims(ds).length">
                <div class="dfp-group-label">维度 (拖入自动 ↓ 展开)</div>
                <div class="dfp-field-list">
                  <div
                    v-for="dim in filteredDims(ds)"
                    :key="'d_' + dim"
                    class="dfp-chip is-dim"
                    draggable="true"
                    :title="`拖拽或双击填入 \${${ds.id}.${dim}}`"
                    @dragstart="onDragStart($event, { dsId: ds.id, field: dim, label: labelOf(ds.modelCode, dim), kind: 'dimension' })"
                    @dblclick="emitQuickInsert({ dsId: ds.id, field: dim, label: labelOf(ds.modelCode, dim), kind: 'dimension' })"
                  >
                    <span class="dfp-chip-badge is-dim">维</span>
                    <span class="dfp-chip-text">{{ labelOf(ds.modelCode, dim) }}</span>
                  </div>
                </div>
              </template>

              <template v-if="filteredMetrics(ds).length">
                <div class="dfp-group-label">指标 (拖入自动 SUM + 数值格式)</div>
                <div class="dfp-field-list">
                  <div
                    v-for="m in filteredMetrics(ds)"
                    :key="'m_' + m"
                    class="dfp-chip is-metric"
                    draggable="true"
                    :title="`拖拽或双击填入 \${${ds.id}.${m}}`"
                    @dragstart="onDragStart($event, { dsId: ds.id, field: m, label: labelOf(ds.modelCode, m), kind: 'metric' })"
                    @dblclick="emitQuickInsert({ dsId: ds.id, field: m, label: labelOf(ds.modelCode, m), kind: 'metric' })"
                  >
                    <span class="dfp-chip-badge is-metric">#</span>
                    <span class="dfp-chip-text">{{ labelOf(ds.modelCode, m) }}</span>
                  </div>
                </div>
              </template>

              <div v-if="!filteredDims(ds).length && !filteredMetrics(ds).length" class="dfp-empty-sub">
                无匹配字段
              </div>
            </template>

            <!-- SQL 数据集：自动解析 SELECT 列 -->
            <template v-else>
              <div class="dfp-group-label">SQL 字段 (自动解析 SELECT 列)</div>
              <div class="dfp-field-list">
                <div
                  v-for="col in filteredSqlCols(ds)"
                  :key="'c_' + col"
                  class="dfp-chip is-col"
                  draggable="true"
                  :title="`拖拽或双击填入 \${${ds.id}.${col}}`"
                  @dragstart="onDragStart($event, { dsId: ds.id, field: col, label: col, kind: inferSqlFieldKind(col) })"
                  @dblclick="emitQuickInsert({ dsId: ds.id, field: col, label: col, kind: inferSqlFieldKind(col) })"
                >
                  <span class="dfp-chip-badge is-col">列</span>
                  <span class="dfp-chip-text">{{ col }}</span>
                </div>
                <div v-if="!filteredSqlCols(ds).length" class="dfp-empty-sub">
                  {{ keyword ? '无匹配字段' : '未能解析列名，请点击右上角配置 SQL' }}
                </div>
              </div>
            </template>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { dmpApi } from '../../api/client';
import type { DatasetDef, DroppedFieldPayload } from '../../types/reportSpec';

defineProps<{
  datasets: DatasetDef[];
}>();

const emit = defineEmits<{
  (e: 'quick-insert', payload: DroppedFieldPayload): void;
  (e: 'open-config'): void;
}>();

const collapsed = ref(false);
const keyword = ref('');
const collapsedDatasets = reactive<Record<string, boolean>>({});
const fieldLabels = ref<Record<string, string>>({});

function isExpanded(dsId: string): boolean {
  return !collapsedDatasets[dsId];
}

function toggleDataset(dsId: string) {
  collapsedDatasets[dsId] = !collapsedDatasets[dsId];
}

function matchesKeyword(modelCode: string | undefined, field: string): boolean {
  const kw = keyword.value.trim().toLowerCase();
  if (!kw) return true;
  const label = labelOf(modelCode, field).toLowerCase();
  return field.toLowerCase().includes(kw) || label.includes(kw);
}

function filteredDims(ds: DatasetDef): string[] {
  return (ds.dimensions || []).filter((dim) => matchesKeyword(ds.modelCode, dim));
}

function filteredMetrics(ds: DatasetDef): string[] {
  return (ds.metrics || []).filter((m) => matchesKeyword(ds.modelCode, m));
}

function filteredSqlCols(ds: DatasetDef): string[] {
  return parseSqlColumns(ds.sql).filter((col) => matchesKeyword(undefined, col));
}

function labelOf(modelCode: string | undefined, field: string): string {
  if (modelCode && fieldLabels.value[`${modelCode}:${field}`]) {
    return `${fieldLabels.value[`${modelCode}:${field}`]} (${field})`;
  }
  return field;
}

function pureLabelOf(modelCode: string | undefined, field: string): string {
  if (modelCode && fieldLabels.value[`${modelCode}:${field}`]) {
    return fieldLabels.value[`${modelCode}:${field}`];
  }
  return field;
}

function onDragStart(e: DragEvent, payload: DroppedFieldPayload) {
  const cleanPayload: DroppedFieldPayload = {
    ...payload,
    label: payload.label?.replace(/\s*\([^)]+\)$/, '') || payload.field,
  };
  e.dataTransfer?.setData('application/x-minidmp-field', JSON.stringify(cleanPayload));
  e.dataTransfer?.setData('text/plain', `\${${payload.dsId}.${payload.field}}`);
  if (e.dataTransfer) {
    e.dataTransfer.effectAllowed = 'copy';
  }
}

function emitQuickInsert(payload: DroppedFieldPayload) {
  emit('quick-insert', {
    ...payload,
    label: payload.label?.replace(/\s*\([^)]+\)$/, '') || payload.field,
  });
}

function parseSqlColumns(sql?: string): string[] {
  if (!sql) return [];
  const match = /\bselect\s+([\s\S]+?)\s+\bfrom\b/i.exec(sql);
  if (!match) return [];
  const selectPart = match[1].trim();
  if (selectPart === '*') return [];
  const items: string[] = [];
  let depth = 0;
  let buf = '';
  for (let i = 0; i < selectPart.length; i++) {
    const ch = selectPart[i];
    if (ch === '(') depth++;
    else if (ch === ')') depth = Math.max(0, depth - 1);
    else if (ch === ',' && depth === 0) {
      items.push(buf.trim());
      buf = '';
      continue;
    }
    buf += ch;
  }
  if (buf.trim()) items.push(buf.trim());

  const cols: string[] = [];
  for (const item of items) {
    const asMatch = /\bas\s+["`']?([a-zA-Z0-9_]+)["`']?\s*$/i.exec(item);
    if (asMatch) {
      cols.push(asMatch[1]);
      continue;
    }
    const parts = item.split(/\s+/);
    const last = parts[parts.length - 1].replace(/^.*\./, '').replace(/["`']/g, '');
    if (/^[a-zA-Z_][a-zA-Z0-9_]*$/.test(last)) {
      cols.push(last);
    }
  }
  return Array.from(new Set(cols));
}

function inferSqlFieldKind(col: string): 'dimension' | 'metric' | 'column' {
  const lower = col.toLowerCase();
  if (/(gmv|amt|amount|revenue|sales|profit|cost|cnt|count|qty|rate|ratio|target|budget|price|sum|avg|total)/.test(lower)) {
    return 'metric';
  }
  if (/(region|city|dept|channel|category|month|date|year|quarter|name|type|status|org)/.test(lower)) {
    return 'dimension';
  }
  return 'column';
}

onMounted(async () => {
  try {
    const [modelsRes, metricsRes] = await Promise.all([
      dmpApi.listDataModels().catch(() => ({ items: [] })),
      dmpApi.listMetrics().catch(() => ({ items: [] })),
    ]);
    const map: Record<string, string> = {};
    for (const m of modelsRes.items || []) {
      const code = m.code || m.modelCode;
      if (!code) continue;
      for (const d of m.dimensions || []) {
        const dCode = typeof d === 'string' ? d : d.code || d.name;
        const dLabel = typeof d === 'string' ? d : d.label || d.displayName || dCode;
        if (dCode) map[`${code}:${dCode}`] = dLabel;
      }
    }
    for (const mt of metricsRes.items || []) {
      const mCode = mt.modelCode || mt.model_code;
      const code = mt.code || mt.metricCode;
      const label = mt.name || mt.displayName || code;
      if (mCode && code) map[`${mCode}:${code}`] = label;
    }
    fieldLabels.value = map;
  } catch {
    // 静默忽略元数据拉取失败，仍展示原始字段名
  }
});

defineExpose({ pureLabelOf });
</script>

<style scoped>
.dfp-shell {
  width: 248px;
  flex-shrink: 0;
  background: var(--color-bg-2);
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  max-height: 700px;
  transition: width 0.18s ease;
}
.dfp-shell.is-collapsed {
  width: 38px;
}
.dfp-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
  padding: 8px 10px;
  border-bottom: 1px solid var(--color-border-2);
}
.dfp-shell.is-collapsed .dfp-header {
  justify-content: center;
  padding: 8px 4px;
}
.dfp-header-actions {
  display: flex;
  align-items: center;
  gap: 2px;
}
.dfp-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text-1);
  white-space: nowrap;
}
.dfp-search-bar {
  padding: 6px 10px 4px;
}
.dfp-tip {
  font-size: 11px;
  color: var(--color-text-3);
  padding: 4px 10px 6px;
  border-bottom: 1px solid var(--color-border-2);
}
.dfp-body {
  flex: 1;
  overflow-y: auto;
  padding: 8px 10px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.dfp-empty,
.dfp-empty-sub {
  font-size: 11.5px;
  color: var(--color-text-3);
  text-align: center;
  padding: 10px 4px;
}
.dfp-ds-block {
  border: 1px solid var(--color-border-2);
  border-radius: 6px;
  background: var(--color-fill-1);
  overflow: hidden;
}
.dfp-ds-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
  padding: 6px 8px;
  cursor: pointer;
  user-select: none;
  background: var(--color-fill-2);
}
.dfp-ds-head:hover {
  background: var(--color-fill-3);
}
.dfp-ds-left {
  display: flex;
  align-items: center;
  gap: 4px;
  min-width: 0;
}
.dfp-tree-arrow {
  font-size: 11px;
  color: var(--color-text-3);
  width: 12px;
  flex-shrink: 0;
}
.dfp-ds-name {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dfp-ds-right {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}
.dfp-ds-edit {
  padding: 0 4px !important;
  color: var(--color-text-3);
}
.dfp-ds-children {
  padding: 6px 8px 8px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  background: var(--color-bg-2);
}
.dfp-group-label {
  font-size: 11px;
  color: var(--color-text-3);
  margin-top: 2px;
}
.dfp-field-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.dfp-chip {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border-radius: 5px;
  font-size: 12px;
  cursor: grab;
  user-select: none;
  border: 1px solid var(--color-border-2);
  background: var(--color-bg-1);
  transition: border-color 0.15s, background 0.15s, transform 0.1s;
}
.dfp-chip:active {
  cursor: grabbing;
}
.dfp-chip.is-dim:hover {
  border-color: #165dff;
  background: #e8f3ff;
}
.dfp-chip.is-metric:hover {
  border-color: #00b42a;
  background: #e8ffea;
}
.dfp-chip.is-col:hover {
  border-color: #722ed1;
  background: #f5e8ff;
}
.dfp-chip-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 17px;
  height: 17px;
  border-radius: 3px;
  font-size: 10.5px;
  font-weight: 700;
  flex-shrink: 0;
}
.dfp-chip-badge.is-dim {
  background: #e8f3ff;
  color: #165dff;
}
.dfp-chip-badge.is-metric {
  background: #e8ffea;
  color: #009a29;
}
.dfp-chip-badge.is-col {
  background: #f5e8ff;
  color: #722ed1;
}
.dfp-chip-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--color-text-1);
}
</style>
