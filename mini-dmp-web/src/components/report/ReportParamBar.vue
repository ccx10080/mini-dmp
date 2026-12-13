<template>
  <div class="rpt-param-bar">
    <div class="rpt-param-fields">
      <template v-for="p in params" :key="p.name">
        <div class="rpt-param-item">
          <span class="rpt-param-label">
            <span v-if="p.required" class="req-star">*</span>{{ p.label || p.name }}
          </span>
          <a-select
            v-if="p.widget === 'SELECT' || p.widget === 'MULTI_SELECT'"
            :model-value="modelValue[p.name]"
            :multiple="p.widget === 'MULTI_SELECT'"
            size="small"
            allow-clear
            :placeholder="`全部${p.label || p.name}`"
            style="min-width: 150px"
            @update:model-value="updateVal(p.name, $event)"
          >
            <a-option v-for="opt in p.staticOptions || []" :key="opt" :value="opt">{{ opt }}</a-option>
          </a-select>
          <a-date-picker
            v-else-if="p.widget === 'DATE_PICKER'"
            :model-value="modelValue[p.name]"
            size="small"
            allow-clear
            style="width: 150px"
            @update:model-value="updateVal(p.name, $event)"
          />
          <a-month-picker
            v-else-if="p.widget === 'MONTH_PICKER'"
            :model-value="modelValue[p.name]"
            size="small"
            allow-clear
            style="width: 140px"
            @update:model-value="updateVal(p.name, $event)"
          />
          <a-input
            v-else
            :model-value="modelValue[p.name]"
            size="small"
            allow-clear
            :placeholder="`输入${p.label || p.name}`"
            style="width: 150px"
            @update:model-value="updateVal(p.name, $event)"
            @press-enter="$emit('query')"
          />
        </div>
      </template>

      <div v-if="!params || params.length === 0" class="rpt-param-empty">
        当前报表未配置动态查询参数
      </div>
    </div>

    <div class="rpt-param-actions">
      <a-tooltip content="切换查看人角色以实时验证语义层 RLS 行级权限隔离效果">
        <a-select
          :model-value="viewerRole"
          size="small"
          style="width: 162px"
          @update:model-value="$emit('update:viewerRole', String($event))"
        >
          <template #prefix><icon-safe /></template>
          <a-option value="admin">管理员 (全量权限)</a-option>
          <a-option value="regional_manager">大区经理 (华东 RLS)</a-option>
          <a-option value="analyst">分析师 (标准权限)</a-option>
        </a-select>
      </a-tooltip>
      <a-button type="primary" size="small" :loading="loading" @click="$emit('query')">
        <template #icon><icon-search /></template>
        查询
      </a-button>
      <a-button size="small" @click="onReset">重置</a-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import type { ParamDef } from '../../types/reportSpec';

const props = defineProps<{
  params: ParamDef[];
  modelValue: Record<string, any>;
  viewerRole: string;
  loading?: boolean;
}>();

const emit = defineEmits<{
  (e: 'update:modelValue', v: Record<string, any>): void;
  (e: 'update:viewerRole', v: string): void;
  (e: 'query'): void;
}>();

function updateVal(name: string, val: any) {
  emit('update:modelValue', { ...props.modelValue, [name]: val });
}

function onReset() {
  emit('update:modelValue', {});
  emit('query');
}
</script>

<style scoped>
.rpt-param-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  background: var(--color-bg-2);
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
}
.rpt-param-fields {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}
.rpt-param-item {
  display: flex;
  align-items: center;
  gap: 6px;
}
.rpt-param-label {
  font-size: 12.5px;
  color: var(--color-text-2);
  white-space: nowrap;
}
.req-star {
  color: #f53f3f;
  margin-right: 2px;
}
.rpt-param-empty {
  font-size: 12px;
  color: var(--color-text-3);
}
.rpt-param-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>
