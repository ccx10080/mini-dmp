<template>
  <div
    class="dmp-card widget-shell"
    :data-widget-id="widget.id"
    :class="[
      {
        'is-editing': editMode,
        'is-selected': selected,
        'is-dragging': dragging,
      },
      activeAlert ? `is-alert-${activeAlert.rule.severity}` : '',
    ]"
    @click="editMode && emit('select', widget.id)"
  >
    <!-- 编辑态悬浮快捷操作条（悬停或选中时浮现，避免全屏按钮噪点） -->
    <div v-if="editMode" class="widget-float-bar" @pointerdown.stop @click.stop>
      <button type="button" class="wf-btn" title="配置组件" @click="emit('configure', widget.id)">配置</button>
      <button type="button" class="wf-btn" title="复制组件" @click="emit('duplicate', widget.id)">复制</button>
      <button
        v-if="plugin?.capabilities.supportsRefresh"
        type="button"
        class="wf-btn"
        title="刷新数据"
        @click="emit('refresh', widget.id)"
      >
        刷新
      </button>
      <button type="button" class="wf-btn is-danger" title="删除组件" @click="emit('remove', widget.id)">删除</button>
    </div>

    <div
      class="widget-header"
      :class="{ 'is-draggable': editMode }"
      @pointerdown="editMode && !renaming && emit('start-drag', $event, widget)"
    >
      <div class="widget-title-wrap">
        <span v-if="editMode" class="drag-grip" title="按住拖拽调整位置">⋮⋮</span>
        <input
          v-if="editMode && renaming"
          ref="renameInputRef"
          v-model="renameDraft"
          class="widget-title-input"
          @pointerdown.stop
          @click.stop
          @blur="commitRename"
          @keydown.enter.prevent="commitRename"
          @keydown.esc.prevent="cancelRename"
        />
        <span
          v-else
          class="widget-title"
          :class="{ 'is-editable': editMode }"
          :title="editMode ? `${widget.title}（双击重命名）` : widget.title"
          @dblclick.stop="startRename"
        >
          {{ widget.title }}
        </span>
        <a-tag
          v-if="activeAlert"
          size="small"
          :color="ALERT_SEVERITY_META[activeAlert.rule.severity].tagColor"
          bordered
          :title="activeAlert.summary"
          class="widget-alert-tag"
        >
          {{ activeAlert.rule.label || ALERT_SEVERITY_META[activeAlert.rule.severity].badge }}
        </a-tag>
        <a-tag v-if="isCrossFilterSource" size="small" color="orange" bordered>联动源</a-tag>
        <a-tag v-else-if="incomingCrossCount > 0" size="small" color="arcoblue" bordered>
          已联动{{ incomingCrossCount > 1 ? ` (${incomingCrossCount})` : '' }}
        </a-tag>
        <span v-if="editMode && dataState.meta?.durationMs !== undefined" class="widget-latency">
          {{ dataState.meta.durationMs }}ms
        </span>
      </div>

      <!-- 预览态：悬停时淡入的极简操作条 -->
      <div v-if="!editMode" class="widget-preview-actions" @pointerdown.stop @click.stop>
        <a-button
          v-if="plugin?.capabilities.supportsRefresh"
          size="mini"
          type="text"
          title="刷新组件数据"
          @click="emit('refresh', widget.id)"
        >
          刷新
        </a-button>
        <a-button
          v-if="!['global-filter', 'date-range-filter'].includes(widget.type)"
          size="mini"
          type="text"
          title="全屏放大查看"
          @click="emit('expand', widget)"
        >
          放大
        </a-button>
        <a-dropdown v-if="hasMorePreviewActions" trigger="click">
          <a-button size="mini" type="text" title="更多操作">⋯</a-button>
          <template #content>
            <a-doption v-if="dataState.resolvedApp" @click="onOpenDrillthrough">穿透底层明细</a-doption>
            <a-doption
              v-if="plugin?.capabilities.supportsOpenAdhoc && dataState.resolvedApp"
              @click="emit('open-adhoc', dataState.resolvedApp)"
            >
              去自助分析探索
            </a-doption>
            <a-doption
              v-if="plugin?.capabilities.supportsOpenApi && dataState.resolvedApp"
              @click="emit('open-api', dataState.resolvedApp.id)"
            >
              发布为数据服务 API
            </a-doption>
          </template>
        </a-dropdown>
      </div>
    </div>

    <div class="widget-body">
      <a-spin :loading="dataState.loading" class="widget-spin">
        <div v-if="dataState.error" class="widget-error">
          <div>{{ dataState.error }}</div>
          <a-button size="mini" type="outline" style="margin-top: 8px" @click="emit('refresh', widget.id)">
            重试
          </a-button>
        </div>
        <component
          :is="plugin.renderer"
          v-else-if="plugin"
          :widget="widget"
          :data-state="dataState"
        />
        <div v-else class="widget-error">未知组件类型：{{ widget.type }}</div>
      </a-spin>
    </div>

    <!-- 右下角拖拽缩放手柄（编辑态悬停或选中时显示） -->
    <div
      v-if="editMode"
      class="resize-handle"
      title="按住右下角拖拽缩放组件宽高"
      @pointerdown.stop="emit('start-resize', $event, widget)"
    >
      <span class="resize-glyph" />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref } from 'vue';
import { widgetRegistry } from '../core/registry';
import { useDashboardBus } from '../core/useDashboardBus';
import { useDashboardContainer } from '../core/useDashboardContainer';
import { ALERT_SEVERITY_META, evaluateWidgetAlert } from '../core/useWidgetAlerts';
import type { DashboardWidgetInstance, WidgetDataState } from '../core/types';
import type { SavedDataApp } from '../../../utils/dataAppsStore';

const props = defineProps<{
  widget: DashboardWidgetInstance;
  dataState: WidgetDataState;
  editMode: boolean;
  selected?: boolean;
  dragging?: boolean;
}>();

const emit = defineEmits<{
  (e: 'select', id: string): void;
  (e: 'refresh', id: string): void;
  (e: 'configure', id: string): void;
  (e: 'duplicate', id: string): void;
  (e: 'rename', id: string, title: string): void;
  (e: 'remove', id: string): void;
  (e: 'expand', widget: DashboardWidgetInstance): void;
  (e: 'open-adhoc', app: SavedDataApp): void;
  (e: 'open-api', appId: string): void;
  (e: 'start-drag', ev: PointerEvent, widget: DashboardWidgetInstance): void;
  (e: 'start-resize', ev: PointerEvent, widget: DashboardWidgetInstance): void;
}>();

const plugin = computed(() => widgetRegistry.get(props.widget.type));
const bus = useDashboardBus();
const container = useDashboardContainer();
const activeAlert = computed(() => evaluateWidgetAlert(props.widget, props.dataState));
const isCrossFilterSource = computed(() =>
  Boolean(bus?.crossFilters.value.some((cf) => cf.sourceWidgetId === props.widget.id))
);
const incomingCrossCount = computed(() => {
  if (!bus || !plugin.value?.capabilities.supportsDataSource || props.widget.linkage?.listenCrossFilter === false) {
    return 0;
  }
  return bus.crossFilters.value.filter((cf) => cf.sourceWidgetId !== props.widget.id).length;
});
const hasMorePreviewActions = computed(() =>
  Boolean(
    props.dataState.resolvedApp &&
      (true ||
        plugin.value?.capabilities.supportsOpenAdhoc ||
        plugin.value?.capabilities.supportsOpenApi)
  )
);

const renaming = ref(false);
const renameDraft = ref('');
const renameInputRef = ref<HTMLInputElement | null>(null);

function startRename() {
  if (!props.editMode) return;
  renameDraft.value = props.widget.title || '';
  renaming.value = true;
  nextTick(() => {
    renameInputRef.value?.focus();
    renameInputRef.value?.select();
  });
}

function commitRename() {
  if (!renaming.value) return;
  const next = renameDraft.value.trim();
  renaming.value = false;
  if (next && next !== props.widget.title) {
    emit('rename', props.widget.id, next);
  }
}

function cancelRename() {
  renaming.value = false;
}

function onOpenDrillthrough() {
  const app = props.dataState.resolvedApp;
  if (!app || !container) return;
  container.openDrillthrough({
    title: props.widget.title,
    modelCode: app.modelCode,
    startDate: app.startDate,
    endDate: app.endDate,
    dateRangePreset: app.dateRangePreset,
  });
}
</script>

<style scoped>
.widget-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  padding: 12px 14px;
  position: relative;
  overflow: hidden;
  transition: box-shadow 0.16s ease, border-color 0.16s ease;
}
.widget-shell.is-editing {
  border: 1px solid var(--dmp-border);
}
.widget-shell.is-editing:hover {
  border-color: rgba(37, 99, 235, 0.45);
}
.widget-shell.is-selected {
  border: 1.5px solid var(--dmp-accent) !important;
  box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.12);
}
.widget-shell.is-dragging {
  opacity: 0.72;
  box-shadow: 0 12px 28px rgba(15, 23, 42, 0.16);
}
.widget-shell.is-alert-critical {
  border: 1.5px solid rgba(239, 68, 68, 0.65) !important;
  box-shadow: 0 0 0 2px rgba(239, 68, 68, 0.1);
}
.widget-shell.is-alert-warning {
  border: 1.5px solid rgba(245, 158, 11, 0.6) !important;
  box-shadow: 0 0 0 2px rgba(245, 158, 11, 0.08);
}
.widget-shell.is-alert-success {
  border: 1.5px solid rgba(16, 185, 129, 0.5) !important;
}
.widget-alert-tag {
  font-weight: 600;
  flex-shrink: 0;
}

/* 编辑态悬浮操作胶囊 */
.widget-float-bar {
  position: absolute;
  top: 8px;
  right: 8px;
  z-index: 8;
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 2px 4px;
  border-radius: 6px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  box-shadow: var(--dmp-shadow-md);
  opacity: 0;
  pointer-events: none;
  transform: translateY(-2px);
  transition: opacity 0.14s ease, transform 0.14s ease;
}
.widget-shell.is-editing:hover .widget-float-bar,
.widget-shell.is-selected .widget-float-bar {
  opacity: 1;
  pointer-events: auto;
  transform: translateY(0);
}
.wf-btn {
  border: none;
  background: transparent;
  color: var(--dmp-text-secondary);
  font-size: 11.5px;
  font-weight: 500;
  padding: 2px 7px;
  border-radius: 4px;
  cursor: pointer;
  transition: background-color 0.12s ease, color 0.12s ease;
}
.wf-btn:hover {
  background: var(--dmp-accent-soft);
  color: var(--dmp-accent);
}
.wf-btn.is-danger:hover {
  background: rgba(239, 68, 68, 0.1);
  color: #dc2626;
}

.widget-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
  flex-shrink: 0;
  min-height: 24px;
}
.widget-header.is-draggable {
  cursor: grab;
  user-select: none;
}
.widget-header.is-draggable:active {
  cursor: grabbing;
}
.widget-title-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 1;
}
.drag-grip {
  color: var(--dmp-text-muted);
  font-size: 13px;
  letter-spacing: -1px;
  opacity: 0.45;
  flex-shrink: 0;
  transition: opacity 0.14s ease;
}
.widget-shell.is-editing:hover .drag-grip,
.widget-shell.is-selected .drag-grip {
  opacity: 0.9;
}
.widget-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--dmp-text);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.widget-title.is-editable {
  cursor: text;
  border-radius: 4px;
  padding: 0 3px;
  margin-left: -3px;
}
.widget-title.is-editable:hover {
  background: var(--dmp-surface-subtle);
}
.widget-title-input {
  font-size: 13px;
  font-weight: 600;
  color: var(--dmp-text);
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-accent);
  border-radius: 4px;
  padding: 1px 6px;
  outline: none;
  width: 180px;
  max-width: 100%;
}
.widget-latency {
  font-size: 11px;
  color: var(--dmp-text-muted);
  font-variant-numeric: tabular-nums;
}

/* 预览态悬停渐显操作条 */
.widget-preview-actions {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
  opacity: 0;
  pointer-events: none;
  transition: opacity 0.14s ease;
}
.widget-shell:hover .widget-preview-actions,
.widget-shell:focus-within .widget-preview-actions {
  opacity: 1;
  pointer-events: auto;
}

.widget-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.widget-spin {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
}
.widget-spin :deep(.arco-spin-children) {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.widget-error {
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  color: #dc2626;
  font-size: 12px;
  padding: 12px;
}
.resize-handle {
  position: absolute;
  right: 2px;
  bottom: 2px;
  width: 18px;
  height: 18px;
  cursor: nwse-resize;
  display: flex;
  align-items: flex-end;
  justify-content: flex-end;
  padding: 3px;
  z-index: 5;
  opacity: 0;
  transition: opacity 0.14s ease;
}
.widget-shell.is-editing:hover .resize-handle,
.widget-shell.is-selected .resize-handle {
  opacity: 1;
}
.resize-glyph {
  width: 9px;
  height: 9px;
  border-right: 2px solid var(--dmp-accent);
  border-bottom: 2px solid var(--dmp-accent);
  border-radius: 0 0 2px 0;
  opacity: 0.75;
}
.resize-handle:hover .resize-glyph {
  opacity: 1;
}
</style>
