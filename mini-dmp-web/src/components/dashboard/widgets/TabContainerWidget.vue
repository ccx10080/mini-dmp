<template>
  <div class="tab-container-widget">
    <!-- 容器内部页签栏：单页签在预览态默认自动隐藏，编辑态始终可见便于增删改排 -->
    <div
      v-if="showTabHeader"
      class="tab-container-header"
      :class="{ 'is-edit': isEditMode, 'is-single': tabs.length <= 1 }"
    >
      <div class="tab-pills">
        <div
          v-for="(tab, idx) in tabs"
          :key="tab.id"
          class="tab-pill"
          :class="{ 'is-active': tab.id === activeTabId }"
          @click="selectTab(tab.id)"
          @dblclick="startRename(tab)"
        >
          <input
            v-if="editingTabId === tab.id"
            ref="renameInputRef"
            v-model="editingTitle"
            class="tab-rename-input"
            maxlength="24"
            @click.stop
            @blur="commitRename(tab.id)"
            @keydown.enter.prevent="commitRename(tab.id)"
            @keydown.esc.prevent="cancelRename"
          />
          <template v-else>
            <span class="tab-pill-title" :title="isEditMode ? '双击重命名页签' : tab.title">
              {{ tab.title }}
            </span>
            <span v-if="tab.widget && getPluginBadge(tab.widget.type)" class="tab-pill-badge">
              {{ getPluginBadge(tab.widget.type) }}
            </span>
          </template>

          <span
            v-if="isEditMode && tab.id === activeTabId && editingTabId !== tab.id"
            class="tab-pill-ops"
            @click.stop
          >
            <button
              v-if="idx > 0"
              type="button"
              class="tab-op-btn"
              title="左移页签"
              @click="moveTab(tab.id, -1)"
            >
              ←
            </button>
            <button
              v-if="idx < tabs.length - 1"
              type="button"
              class="tab-op-btn"
              title="右移页签"
              @click="moveTab(tab.id, 1)"
            >
              →
            </button>
            <button
              v-if="tabs.length > 1"
              type="button"
              class="tab-op-btn is-danger"
              title="删除此页签"
              @click="removeTab(tab.id)"
            >
              ×
            </button>
          </span>
        </div>

        <button
          v-if="isEditMode"
          type="button"
          class="tab-add-btn"
          title="新增页签"
          @click="addTab"
        >
          + 页签
        </button>

        <span v-if="isEditMode && tabs.length <= 1 && hideHeaderWhenSingleTab" class="tab-single-hint">
          单页签在预览态自动隐藏页签栏
        </span>
      </div>

      <!-- 当前激活页签子组件的快捷操作 -->
      <a-space v-if="activeTab?.widget" size="mini" class="tab-child-actions">
        <a-button
          v-if="isEditMode"
          size="mini"
          type="text"
          @click="onConfigureChild"
        >
          配置内容
        </a-button>
        <a-button
          v-if="isEditMode"
          size="mini"
          type="text"
          status="warning"
          @click="clearActiveChild"
        >
          更换组件
        </a-button>
        <a-button
          v-if="!isEditMode && childDataState.resolvedApp"
          size="mini"
          type="text"
          @click="openChildDrillthrough"
        >
          明细
        </a-button>
        <a-button
          v-if="!isEditMode && childPlugin?.capabilities.supportsOpenApi && childDataState.resolvedApp"
          size="mini"
          type="text"
          @click="container?.openApi(childDataState.resolvedApp.id)"
        >
          API
        </a-button>
        <a-button
          v-if="!isEditMode && childPlugin?.capabilities.supportsOpenAdhoc && childDataState.resolvedApp"
          size="mini"
          type="text"
          @click="container?.openAdhoc(childDataState.resolvedApp)"
        >
          探索
        </a-button>
        <a-button
          v-if="childPlugin?.capabilities.supportsRefresh"
          size="mini"
          type="text"
          @click="refreshActiveChild"
        >
          刷新
        </a-button>
      </a-space>
    </div>

    <!-- 当前激活页签内容区 -->
    <div class="tab-container-body">
      <template v-if="activeTab?.widget && childPlugin">
        <a-spin :loading="childDataState.loading" class="tab-child-spin">
          <div v-if="childDataState.error" class="tab-child-error">
            <div>{{ childDataState.error }}</div>
            <a-button size="mini" type="outline" style="margin-top: 8px" @click="refreshActiveChild">
              重试
            </a-button>
          </div>
          <component
            :is="childPlugin.renderer"
            v-else
            :widget="activeTab.widget"
            :data-state="childDataState"
          />
        </a-spin>
      </template>

      <!-- 编辑态空页签：内联一键放入组件 / 即席分析 / 中国式报表 -->
      <div v-else-if="isEditMode && activeTab" class="tab-empty-picker">
        <div class="picker-title">为页签「{{ activeTab.title }}」添加内嵌组件</div>

        <div class="picker-group">
          <span class="picker-label">组件插件</span>
          <a-space size="mini" wrap>
            <a-button
              v-for="p in childPlugins"
              :key="p.type"
              size="mini"
              type="outline"
              @click="assignChildByType(p.type)"
            >
              + {{ p.name }}
            </a-button>
          </a-space>
        </div>

        <div v-if="savedApps.length" class="picker-group">
          <span class="picker-label">自助分析</span>
          <a-space size="mini" wrap>
            <a-button
              v-for="app in savedApps.slice(0, 5)"
              :key="app.id"
              size="mini"
              @click="assignSavedApp(app)"
            >
              + {{ app.name }}
            </a-button>
          </a-space>
        </div>

        <div v-if="quickReports.length" class="picker-group">
          <span class="picker-label">电子表格</span>
          <a-space size="mini" wrap>
            <a-button
              v-for="rpt in quickReports"
              :key="rpt.reportId"
              size="mini"
              @click="assignChineseReport(rpt)"
            >
              + {{ rpt.name }}
            </a-button>
          </a-space>
        </div>
      </div>

      <!-- 预览态空页签 -->
      <div v-else class="tab-empty-view">
        当前页签暂未配置组件，进入「编辑布局」即可嵌入图表或报表
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import { widgetRegistry } from '../core/registry';
import { useDashboardContainer } from '../core/useDashboardContainer';
import type {
  DashboardWidgetInstance,
  ReportSummaryItem,
  TabContainerItem,
  WidgetDataState,
} from '../core/types';
import type { SavedDataApp } from '../../../utils/dataAppsStore';

const props = defineProps<{
  widget: DashboardWidgetInstance;
  dataState: WidgetDataState;
}>();

const container = useDashboardContainer();
const emptyState: WidgetDataState = { loading: false, rows: [], meta: null };

const isEditMode = computed(() => Boolean(container?.editMode.value));
const savedApps = computed(() => container?.savedApps.value || []);
const reportList = computed(() => container?.reportList.value || []);
const quickReports = computed(() => {
  const pubs = reportList.value.filter((r) => r.status === 'PUBLISHED');
  return (pubs.length ? pubs : reportList.value).slice(0, 5);
});
const childPlugins = computed(() =>
  widgetRegistry.list().filter((p) => p.type !== 'tab-container')
);

function ensureTabs(): TabContainerItem[] {
  if (!Array.isArray(props.widget.props.tabs) || props.widget.props.tabs.length === 0) {
    props.widget.props.tabs = [
      { id: `tab_${Date.now()}_1`, title: '页签 1', widget: null },
      { id: `tab_${Date.now()}_2`, title: '页签 2', widget: null },
    ];
  }
  return props.widget.props.tabs as TabContainerItem[];
}

const tabs = computed<TabContainerItem[]>(() => ensureTabs());

const activeTabId = computed<string>(() => {
  const list = tabs.value;
  const stored = container?.activeTabMap[props.widget.id];
  if (stored && list.some((t) => t.id === stored)) return stored;
  const defId = props.widget.props?.defaultActiveTabId;
  if (defId && list.some((t) => t.id === defId)) return defId;
  return list[0]?.id || '';
});

const activeTab = computed<TabContainerItem | null>(() => {
  return tabs.value.find((t) => t.id === activeTabId.value) || tabs.value[0] || null;
});

const hideHeaderWhenSingleTab = computed(() => props.widget.props?.hideHeaderWhenSingleTab !== false);
const showTabHeader = computed(() => {
  if (isEditMode.value) return true;
  if (tabs.value.length <= 1 && hideHeaderWhenSingleTab.value) return false;
  return true;
});

const childPlugin = computed(() => {
  const w = activeTab.value?.widget;
  return w ? widgetRegistry.get(w.type) : undefined;
});

const childDataState = computed<WidgetDataState>(() => {
  const w = activeTab.value?.widget;
  if (!w || !container) return emptyState;
  return container.widgetDataMap[w.id] || emptyState;
});

function getPluginBadge(type: string): string {
  return widgetRegistry.get(type)?.badge || '';
}

function selectTab(tabId: string) {
  if (container) {
    container.activeTabMap[props.widget.id] = tabId;
  }
}

// 切换页签或首次渲染时懒加载当前激活页签的子组件数据
watch(
  () => activeTab.value?.widget?.id,
  () => {
    const child = activeTab.value?.widget;
    if (child && container) {
      container.ensureChildLoaded(child, false);
    }
  },
  { immediate: true }
);

// 行内重命名页签
const editingTabId = ref('');
const editingTitle = ref('');
const renameInputRef = ref<HTMLInputElement[] | HTMLInputElement | null>(null);

function startRename(tab: TabContainerItem) {
  if (!isEditMode.value) return;
  editingTabId.value = tab.id;
  editingTitle.value = tab.title;
  nextTick(() => {
    const el = Array.isArray(renameInputRef.value) ? renameInputRef.value[0] : renameInputRef.value;
    el?.focus();
    el?.select();
  });
}

function commitRename(tabId: string) {
  if (editingTabId.value !== tabId) return;
  const next = editingTitle.value.trim();
  const target = tabs.value.find((t) => t.id === tabId);
  if (target && next && next !== target.title) {
    target.title = next;
    container?.markDirty();
  }
  editingTabId.value = '';
}

function cancelRename() {
  editingTabId.value = '';
}

function addTab() {
  const list = ensureTabs();
  const newTab: TabContainerItem = {
    id: `tab_${Date.now()}_${Math.random().toString(36).slice(2, 5)}`,
    title: `页签 ${list.length + 1}`,
    widget: null,
  };
  list.push(newTab);
  selectTab(newTab.id);
  container?.markDirty();
}

function moveTab(tabId: string, delta: -1 | 1) {
  const list = ensureTabs();
  const idx = list.findIndex((t) => t.id === tabId);
  const nextIdx = idx + delta;
  if (idx < 0 || nextIdx < 0 || nextIdx >= list.length) return;
  const [item] = list.splice(idx, 1);
  list.splice(nextIdx, 0, item);
  container?.markDirty();
}

function removeTab(tabId: string) {
  const list = ensureTabs();
  if (list.length <= 1) return;
  const idx = list.findIndex((t) => t.id === tabId);
  if (idx < 0) return;
  list.splice(idx, 1);
  if (activeTabId.value === tabId) {
    const next = list[Math.max(0, idx - 1)] || list[0];
    if (next) selectTab(next.id);
  }
  container?.markDirty();
}

function assignChild(instance: DashboardWidgetInstance, suggestedTabTitle?: string) {
  const tab = activeTab.value;
  if (!tab) return;
  tab.widget = instance;
  if (suggestedTabTitle && /^页签\s*\d+$/.test(tab.title.trim())) {
    tab.title = suggestedTabTitle.slice(0, 14);
  }
  container?.markDirty();
  container?.ensureChildLoaded(instance, true);
}

function assignChildByType(type: string) {
  let overrides: Partial<DashboardWidgetInstance> | undefined;
  if (type === 'chinese-report') {
    const firstRpt = quickReports.value[0];
    if (firstRpt) {
      overrides = {
        title: firstRpt.name,
        dataSource: {
          kind: 'REPORT_DEF',
          refId: firstRpt.reportId,
          shortCode: firstRpt.status === 'PUBLISHED' ? firstRpt.shortCode : '',
        },
      };
    }
  }
  const instance = widgetRegistry.createInstance(type, overrides, []);
  assignChild(instance, instance.title);
}

function assignSavedApp(app: SavedDataApp) {
  const isPivot = app.chartType === 'pivot';
  const instance = widgetRegistry.createInstance(
    'adhoc-embed',
    {
      title: app.name,
      dataSource: { kind: 'SAVED_APP', refId: app.id },
      props: {
        displayMode: isPivot ? 'pivot' : 'chart',
        chartKind: isPivot ? 'bar' : app.chartType === 'table' ? 'bar' : app.chartType,
        compactToolbar: true,
      },
    },
    []
  );
  assignChild(instance, app.name);
}

function assignChineseReport(rpt: ReportSummaryItem) {
  const instance = widgetRegistry.createInstance(
    'chinese-report',
    {
      title: rpt.name,
      dataSource: {
        kind: 'REPORT_DEF',
        refId: rpt.reportId,
        shortCode: rpt.status === 'PUBLISHED' ? rpt.shortCode : '',
      },
      props: {
        sheetIndex: 0,
        pageSize: 30,
        showToolbar: true,
        showExport: true,
        compactDensity: true,
      },
    },
    []
  );
  assignChild(instance, rpt.name);
}

function clearActiveChild() {
  const tab = activeTab.value;
  if (!tab) return;
  tab.widget = null;
  container?.markDirty();
}

function onConfigureChild() {
  const tab = activeTab.value;
  if (!tab?.widget || !container) return;
  container.configureChild(props.widget.id, tab.id, tab.widget);
}

function openChildDrillthrough() {
  const child = activeTab.value?.widget;
  const app = childDataState.value.resolvedApp;
  if (!child || !app || !container) return;
  container.openDrillthrough({
    title: child.title || activeTab.value?.title || props.widget.title,
    modelCode: app.modelCode,
    startDate: app.startDate,
    endDate: app.endDate,
    dateRangePreset: app.dateRangePreset,
  });
}

function refreshActiveChild() {
  const child = activeTab.value?.widget;
  if (child && container) {
    container.ensureChildLoaded(child, true);
  }
}
</script>

<style scoped>
.tab-container-widget {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  gap: 8px;
}
.tab-container-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--dmp-border, #e5e6eb);
  flex-shrink: 0;
  flex-wrap: wrap;
}
.tab-container-header.is-edit.is-single {
  border-bottom-style: dashed;
}
.tab-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  min-width: 0;
  flex: 1;
}
.tab-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 10px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 500;
  color: var(--dmp-text-secondary, #4e5969);
  background: var(--dmp-surface-subtle, #f2f3f5);
  border: 1px solid transparent;
  cursor: pointer;
  user-select: none;
  transition: all 0.14s ease;
}
.tab-pill:hover {
  color: #165dff;
  background: rgba(22, 93, 255, 0.08);
}
.tab-pill.is-active {
  color: #165dff;
  font-weight: 600;
  background: rgba(22, 93, 255, 0.11);
  border-color: rgba(22, 93, 255, 0.32);
}
.tab-pill-title {
  max-width: 140px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tab-pill-badge {
  font-size: 10px;
  padding: 0 4px;
  line-height: 15px;
  border-radius: 3px;
  background: rgba(22, 93, 255, 0.12);
  color: #165dff;
}
.tab-rename-input {
  width: 96px;
  height: 20px;
  padding: 0 4px;
  font-size: 12px;
  border: 1px solid #165dff;
  border-radius: 4px;
  outline: none;
  background: #fff;
  color: #1d2129;
}
.tab-pill-ops {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  margin-left: 2px;
}
.tab-op-btn {
  border: none;
  background: transparent;
  color: var(--dmp-text-secondary, #4e5969);
  font-size: 11px;
  line-height: 1;
  padding: 2px 3px;
  border-radius: 3px;
  cursor: pointer;
}
.tab-op-btn:hover {
  background: rgba(22, 93, 255, 0.14);
  color: #165dff;
}
.tab-op-btn.is-danger:hover {
  background: rgba(245, 63, 63, 0.14);
  color: #f53f3f;
}
.tab-add-btn {
  height: 26px;
  padding: 0 9px;
  border-radius: 6px;
  font-size: 11.5px;
  font-weight: 500;
  color: #165dff;
  background: transparent;
  border: 1px dashed rgba(22, 93, 255, 0.45);
  cursor: pointer;
}
.tab-add-btn:hover {
  background: rgba(22, 93, 255, 0.08);
}
.tab-single-hint {
  font-size: 11px;
  color: var(--dmp-text-secondary, #86909c);
  margin-left: 4px;
}
.tab-child-actions {
  flex-shrink: 0;
}
.tab-container-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.tab-child-spin {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
}
.tab-child-spin :deep(.arco-spin-children) {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.tab-child-error {
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  color: #f53f3f;
  font-size: 12px;
  text-align: center;
  padding: 12px;
}
.tab-empty-picker {
  height: 100%;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 10px;
  padding: 14px 16px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle, #f7f8fa);
  border: 1px dashed var(--dmp-border, #d9dde5);
  overflow-y: auto;
}
.picker-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--dmp-text, #1d2129);
}
.picker-group {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.picker-label {
  font-size: 11.5px;
  color: var(--dmp-text-secondary, #86909c);
  min-width: 64px;
  flex-shrink: 0;
}
.tab-empty-view {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--dmp-text-secondary, #86909c);
  font-size: 12px;
}
</style>
