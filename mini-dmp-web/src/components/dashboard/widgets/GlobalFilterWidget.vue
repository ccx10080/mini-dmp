<template>
  <div class="filter-widget">
    <!-- 模式 A：日期范围筛选组件 -->
    <template v-if="filterKind === 'date-range'">
      <div class="fw-row">
        <a-range-picker
          :model-value="dateRangeModel"
          size="small"
          style="width: 100%"
          :placeholder="['开始日期', '结束日期']"
          :shortcuts="dateShortcuts"
          shortcuts-position="left"
          allow-clear
          @change="onDateRangeChange"
        />
      </div>
      <div v-if="showPresets" class="fw-presets">
        <button
          v-for="p in DATE_PRESETS"
          :key="p.value"
          type="button"
          class="fw-pill"
          :class="{ 'is-active': activeDatePreset === p.value }"
          @click="onPresetClick(p.value)"
        >
          {{ p.label }}
        </button>
        <button
          v-if="activeDatePreset || dateRangeModel.length"
          type="button"
          class="fw-pill is-clear"
          @click="clearDate"
        >
          清空
        </button>
      </div>
    </template>

    <!-- 模式 B：维度下拉多选 / 单选 / 胶囊平铺 -->
    <template v-else>
      <template v-if="selectMode === 'pills'">
        <div class="fw-pills-wrap">
          <button
            type="button"
            class="fw-pill"
            :class="{ 'is-active': selectedValues.length === 0 }"
            @click="clearDim"
          >
            全部
          </button>
          <button
            v-for="opt in options"
            :key="opt"
            type="button"
            class="fw-pill"
            :class="{ 'is-active': selectedValues.includes(opt) }"
            @click="togglePillValue(opt)"
          >
            {{ opt }}
          </button>
        </div>
      </template>

      <template v-else-if="selectMode === 'single'">
        <a-select
          :model-value="selectedValues[0] || ''"
          size="small"
          allow-clear
          allow-search
          :loading="loadingOptions"
          :placeholder="placeholderText"
          style="width: 100%"
          @update:model-value="onSingleChange"
        >
          <a-option v-for="opt in options" :key="opt" :value="opt">{{ opt }}</a-option>
        </a-select>
      </template>

      <template v-else>
        <a-select
          :model-value="selectedValues"
          size="small"
          multiple
          :max-tag-count="2"
          allow-clear
          allow-search
          :loading="loadingOptions"
          :placeholder="placeholderText"
          style="width: 100%"
          @update:model-value="onMultiChange"
        >
          <a-option v-for="opt in options" :key="opt" :value="opt">{{ opt }}</a-option>
          <template #footer>
            <div class="fw-dropdown-footer">
              <a-button size="mini" type="text" @click="selectAll">全选 ({{ options.length }})</a-button>
              <a-button size="mini" type="text" status="warning" @click="clearDim">清空</a-button>
            </div>
          </template>
        </a-select>
      </template>

      <div class="fw-meta">
        <span>联动维度：<code>{{ dimField }}</code></span>
        <span v-if="selectedValues.length" class="fw-selected-count">已选 {{ selectedValues.length }} 项</span>
        <span v-else>当前：全部</span>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { buildDateRangeShortcuts, fetchDimensionOptions } from '../core/useDimOptions';
import { useDashboardBus } from '../core/useDashboardBus';
import type { DashboardWidgetInstance, WidgetDataState } from '../core/types';

const props = defineProps<{
  widget: DashboardWidgetInstance;
  dataState: WidgetDataState;
}>();

const bus = useDashboardBus();

const DATE_PRESETS = [
  { value: 'LAST_7D', label: '近 7 天' },
  { value: 'LAST_30D', label: '近 30 天' },
  { value: 'MTD', label: '本月' },
  { value: 'QTD', label: '本季' },
  { value: 'YTD', label: '本年' },
];

const dateShortcuts = buildDateRangeShortcuts();

const filterKind = computed<'dim-select' | 'date-range'>(() =>
  props.widget.props?.filterKind === 'date-range' ? 'date-range' : 'dim-select'
);
const selectMode = computed<'multi' | 'single' | 'pills'>(() => {
  const m = props.widget.props?.selectMode;
  return m === 'single' || m === 'pills' ? m : 'multi';
});
const dimField = computed(() => String(props.widget.props?.dim || 'region_name'));
const modelCode = computed(() => String(props.widget.props?.modelCode || 'sm_trade_order'));
const showPresets = computed(() => props.widget.props?.showPresets !== false);
const placeholderText = computed(
  () => String(props.widget.props?.placeholder || `请选择${props.widget.title || dimField.value}（支持多选）`)
);

const options = ref<string[]>([]);
const loadingOptions = ref(false);

async function loadOptions() {
  if (filterKind.value !== 'dim-select') return;
  loadingOptions.value = true;
  try {
    options.value = await fetchDimensionOptions(dimField.value, modelCode.value);
  } finally {
    loadingOptions.value = false;
  }
}

const selectedValues = computed<string[]>(() => {
  return bus?.globalFilters.dims[dimField.value] || [];
});

const activeDatePreset = computed(() => bus?.globalFilters.datePreset || '');
const dateRangeModel = computed<string[]>(() => {
  if (bus?.globalFilters.startDate && bus?.globalFilters.endDate) {
    return [bus.globalFilters.startDate, bus.globalFilters.endDate];
  }
  return [];
});

function onMultiChange(vals: any) {
  bus?.setDimFilter(dimField.value, Array.isArray(vals) ? vals.map(String) : []);
}

function onSingleChange(val: any) {
  const s = String(val || '').trim();
  bus?.setDimFilter(dimField.value, s ? [s] : []);
}

function togglePillValue(opt: string) {
  const cur = [...selectedValues.value];
  const idx = cur.indexOf(opt);
  if (idx >= 0) cur.splice(idx, 1);
  else cur.push(opt);
  bus?.setDimFilter(dimField.value, cur);
}

function selectAll() {
  bus?.setDimFilter(dimField.value, [...options.value]);
}

function clearDim() {
  bus?.setDimFilter(dimField.value, []);
}

function onDateRangeChange(val: any) {
  if (Array.isArray(val) && val.length === 2 && val[0] && val[1]) {
    bus?.setDateFilter({ startDate: String(val[0]), endDate: String(val[1]) });
  } else {
    bus?.setDateFilter({});
  }
}

function onPresetClick(preset: string) {
  if (activeDatePreset.value === preset) {
    bus?.setDateFilter({});
  } else {
    bus?.setDateFilter({ datePreset: preset });
  }
}

function clearDate() {
  bus?.setDateFilter({});
}

watch([filterKind, dimField, modelCode], loadOptions);
onMounted(loadOptions);
</script>

<style scoped>
.filter-widget {
  height: 100%;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 8px;
  padding: 2px 0;
}
.fw-row {
  width: 100%;
}
.fw-presets,
.fw-pills-wrap {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}
.fw-pill {
  border: 1px solid var(--dmp-border, #e5e6eb);
  background: var(--dmp-surface-subtle, #f7f8fa);
  color: var(--dmp-text-secondary, #4e5969);
  border-radius: 5px;
  font-size: 11.5px;
  padding: 2px 8px;
  cursor: pointer;
  transition: all 0.14s ease;
}
.fw-pill:hover {
  border-color: #165dff;
  color: #165dff;
}
.fw-pill.is-active {
  background: rgba(22, 93, 255, 0.12);
  border-color: #165dff;
  color: #165dff;
  font-weight: 600;
}
.fw-pill.is-clear {
  border-style: dashed;
  color: #ff7d00;
}
.fw-dropdown-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 8px;
  border-top: 1px solid var(--dmp-border, #e5e6eb);
}
.fw-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  color: var(--dmp-text-secondary, #86909c);
}
.fw-meta code {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 10.5px;
}
.fw-selected-count {
  color: #165dff;
  font-weight: 600;
}
</style>
