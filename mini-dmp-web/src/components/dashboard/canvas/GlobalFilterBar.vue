<template>
  <div
    class="dmp-card global-filter-bar"
    :class="{ 'is-fullscreen': isFullscreen, 'is-mobile': isMobile }"
  >
    <!-- 移动端折叠触发条：避免首屏被筛选器占满 -->
    <div v-if="isMobile" class="gfb-mobile-bar" @click="mobileExpanded = !mobileExpanded">
      <span class="gfb-label">全局筛选与联动</span>
      <a-tag v-if="bus.activeFilterCount.value > 0" size="small" color="arcoblue" bordered>
        已选 {{ bus.activeFilterCount.value }} 项
      </a-tag>
      <span class="gfb-mobile-toggle">{{ mobileExpanded ? '收起 ▴' : '展开 ▾' }}</span>
    </div>

    <div v-show="!isMobile || mobileExpanded" class="gfb-left">
      <span v-if="!isMobile" class="gfb-label">全局筛选</span>

      <a-select
        :model-value="bus.globalFilters.datePreset"
        size="mini"
        style="width: 118px"
        placeholder="时间预设"
        allow-clear
        @update:model-value="onDatePresetChange"
      >
        <a-option value="">默认周期</a-option>
        <a-option value="LAST_7D">近 7 天</a-option>
        <a-option value="LAST_30D">近 30 天</a-option>
        <a-option value="MTD">本月至今</a-option>
        <a-option value="QTD">本季至今</a-option>
        <a-option value="YTD">本年至今</a-option>
      </a-select>

      <a-range-picker
        :model-value="dateRangeModel"
        size="mini"
        style="width: 228px"
        :placeholder="['开始日期', '结束日期']"
        :shortcuts="dateShortcuts"
        shortcuts-position="left"
        allow-clear
        @change="onDateRangeChange"
      />

      <div v-for="f in filterDefs" :key="f.dim" class="gfb-dim-item">
        <a-select
          v-if="f.controlType === 'single-select'"
          :model-value="(bus.globalFilters.dims[f.dim] || [])[0] || ''"
          size="mini"
          allow-clear
          allow-search
          :placeholder="`全部${f.label}`"
          style="min-width: 132px; max-width: 184px"
          @update:model-value="(val: any) => onSingleDimChange(f.dim, val)"
        >
          <a-option v-for="opt in dimOptionsMap[f.dim] || []" :key="opt" :value="opt">
            {{ opt }}
          </a-option>
        </a-select>

        <a-select
          v-else
          :model-value="bus.globalFilters.dims[f.dim] || []"
          size="mini"
          multiple
          :max-tag-count="1"
          allow-clear
          allow-search
          :placeholder="`全部${f.label}`"
          style="min-width: 142px; max-width: 210px"
          @update:model-value="(vals: any) => onDimChange(f.dim, vals)"
        >
          <a-option v-for="opt in dimOptionsMap[f.dim] || []" :key="opt" :value="opt">
            {{ opt }}
          </a-option>
          <template #footer>
            <div class="gfb-dropdown-footer">
              <a-button size="mini" type="text" @click="selectAllDim(f.dim)">
                全选 ({{ (dimOptionsMap[f.dim] || []).length }})
              </a-button>
              <a-button size="mini" type="text" status="warning" @click="onDimChange(f.dim, [])">
                清空
              </a-button>
            </div>
          </template>
        </a-select>
      </div>

      <a-button
        v-if="editMode && !isFullscreen"
        size="mini"
        type="dashed"
        @click="openConfigModal"
      >
        + 配置筛选器
      </a-button>
    </div>

    <div class="gfb-right">
      <!-- 多条件叠加跨图联动指示胶囊 -->
      <a-tag
        v-if="bus.crossFilters.value.length >= 2"
        color="orangered"
        size="small"
        bordered
      >
        叠加 {{ bus.crossFilters.value.length }} 项联动
      </a-tag>
      <a-tag
        v-for="cf in bus.crossFilters.value"
        :key="`${cf.sourceWidgetId}::${cf.dim}`"
        color="arcoblue"
        closable
        size="small"
        class="cross-filter-pill"
        @close="bus.removeCrossFilter(cf.sourceWidgetId, cf.dim)"
      >
        联动：{{ cf.dimLabel || cf.dim }} = {{ cf.value }}
        <span class="cf-src">({{ cf.sourceTitle }})</span>
      </a-tag>

      <a-button
        v-if="bus.activeFilterCount.value > 0"
        size="mini"
        type="text"
        status="warning"
        @click="bus.resetAllFilters()"
      >
        重置筛选 ({{ bus.activeFilterCount.value }})
      </a-button>
    </div>

    <!-- 编辑态：全局筛选器配置弹窗 -->
    <a-modal
      v-model:visible="configVisible"
      title="配置全局筛选器"
      :width="560"
      @ok="saveFilterConfig"
    >
      <div class="gfb-cfg-list">
        <div v-for="(item, idx) in draftFilters" :key="idx" class="gfb-cfg-row">
          <a-select
            v-model="item.dim"
            size="small"
            allow-create
            placeholder="维度字段"
            style="width: 140px"
            @change="(v: any) => onPresetDimPicked(item, String(v))"
          >
            <a-option v-for="c in COMMON_FILTER_DIMS" :key="c.dim" :value="c.dim">
              {{ c.dim }} ({{ c.label }})
            </a-option>
          </a-select>
          <a-input v-model="item.label" size="small" placeholder="显示名称" style="width: 104px" />
          <a-select v-model="item.controlType" size="small" style="width: 108px">
            <a-option value="multi-select">下拉多选</a-option>
            <a-option value="single-select">下拉单选</a-option>
          </a-select>
          <a-input v-model="item.modelCode" size="small" placeholder="语义模型" style="flex: 1" />
          <a-button size="mini" status="danger" type="text" @click="draftFilters.splice(idx, 1)">删除</a-button>
        </div>

        <a-button size="small" type="dashed" long @click="addDraftFilter">+ 添加维度筛选器</a-button>
      </div>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import {
  buildDateRangeShortcuts,
  COMMON_FILTER_DIMS,
  fetchDimensionOptions,
} from '../core/useDimOptions';
import type { DashboardBus } from '../core/useDashboardBus';
import type { GlobalFilterDef } from '../core/types';

const props = defineProps<{
  bus: DashboardBus;
  filters?: GlobalFilterDef[];
  editMode?: boolean;
  isFullscreen?: boolean;
  isMobile?: boolean;
}>();

const mobileExpanded = ref(false);

const emit = defineEmits<{
  (e: 'change'): void;
  (e: 'update-filters', next: GlobalFilterDef[]): void;
}>();

const DEFAULT_FILTERS: GlobalFilterDef[] = [
  { dim: 'region_name', label: '大区', modelCode: 'sm_trade_order', controlType: 'multi-select' },
  { dim: 'channel', label: '渠道', modelCode: 'sm_trade_order', controlType: 'multi-select' },
];

const dateShortcuts = buildDateRangeShortcuts();
const filterDefs = computed(() => (props.filters?.length ? props.filters : DEFAULT_FILTERS));
const dimOptionsMap = reactive<Record<string, string[]>>({});

const dateRangeModel = computed<string[]>(() => {
  if (props.bus.globalFilters.startDate && props.bus.globalFilters.endDate) {
    return [props.bus.globalFilters.startDate, props.bus.globalFilters.endDate];
  }
  return [];
});

async function loadDimOptions() {
  await Promise.all(
    filterDefs.value.map(async (f) => {
      dimOptionsMap[f.dim] = await fetchDimensionOptions(f.dim, f.modelCode || 'sm_trade_order');
    })
  );
}

function onDatePresetChange(val: any) {
  props.bus.setDateFilter({ datePreset: String(val || '') });
}

function onDateRangeChange(val: any) {
  if (Array.isArray(val) && val.length === 2 && val[0] && val[1]) {
    props.bus.setDateFilter({ startDate: String(val[0]), endDate: String(val[1]) });
  } else {
    props.bus.setDateFilter({});
  }
}

function onDimChange(dim: string, vals: any) {
  props.bus.setDimFilter(dim, Array.isArray(vals) ? vals.map(String) : []);
}

function onSingleDimChange(dim: string, val: any) {
  const s = String(val || '').trim();
  props.bus.setDimFilter(dim, s ? [s] : []);
}

function selectAllDim(dim: string) {
  props.bus.setDimFilter(dim, [...(dimOptionsMap[dim] || [])]);
}

// 编辑态配置筛选器弹窗
const configVisible = ref(false);
const draftFilters = ref<GlobalFilterDef[]>([]);

function openConfigModal() {
  draftFilters.value = filterDefs.value.map((f) => ({
    dim: f.dim,
    label: f.label,
    modelCode: f.modelCode || 'sm_trade_order',
    controlType: f.controlType || 'multi-select',
  }));
  configVisible.value = true;
}

function addDraftFilter() {
  const used = new Set(draftFilters.value.map((f) => f.dim));
  const candidate = COMMON_FILTER_DIMS.find((c) => !used.has(c.dim));
  draftFilters.value.push({
    dim: candidate?.dim || 'order_status',
    label: candidate?.label || '新筛选维度',
    modelCode: candidate?.modelCode || 'sm_trade_order',
    controlType: 'multi-select',
  });
}

function onPresetDimPicked(item: GlobalFilterDef, dim: string) {
  const found = COMMON_FILTER_DIMS.find((c) => c.dim === dim);
  if (found) {
    item.label = found.label;
    item.modelCode = found.modelCode;
  }
}

function saveFilterConfig() {
  const cleaned = draftFilters.value
    .map((f) => ({
      dim: f.dim.trim(),
      label: f.label.trim() || f.dim.trim(),
      modelCode: (f.modelCode || 'sm_trade_order').trim(),
      controlType: f.controlType || 'multi-select',
    }))
    .filter((f) => Boolean(f.dim));
  emit('update-filters', cleaned);
  configVisible.value = false;
}

watch(filterDefs, loadDimOptions, { deep: true });
onMounted(loadDimOptions);
</script>

<style scoped>
.global-filter-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 16px;
}
.global-filter-bar.is-fullscreen {
  padding: 8px 16px;
}
.global-filter-bar.is-mobile {
  padding: 8px 12px;
  flex-direction: column;
  align-items: stretch;
  gap: 8px;
}
.gfb-mobile-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  user-select: none;
}
.gfb-mobile-toggle {
  margin-left: auto;
  font-size: 11.5px;
  color: #165dff;
  font-weight: 500;
}
.gfb-left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.global-filter-bar.is-mobile .gfb-left {
  flex-direction: column;
  align-items: stretch;
}
.global-filter-bar.is-mobile .gfb-dim-item,
.global-filter-bar.is-mobile :deep(.arco-select),
.global-filter-bar.is-mobile :deep(.arco-picker) {
  width: 100% !important;
  max-width: 100% !important;
}
.gfb-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin-right: 2px;
}
.gfb-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.gfb-dropdown-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 8px;
  border-top: 1px solid var(--dmp-border, #e5e6eb);
}
.cross-filter-pill {
  font-weight: 500;
}
.cf-src {
  margin-left: 4px;
  opacity: 0.78;
  font-weight: 400;
}
.gfb-cfg-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.gfb-cfg-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>
