<template>
  <div class="workbench-tabs-shell">
    <!-- 多标签工作簿栏（固定「分析库」首标签 + 多实例探索标签） -->
    <div class="wb-tab-bar">
      <div class="wb-tabs-scroll">
        <div
          class="wb-tab-item wb-library-tab"
          :class="{ active: activeTabId === LIBRARY_TAB_ID }"
          @click="openLibraryTab"
        >
          <span class="wb-tab-badge lib">库</span>
          <span class="wb-tab-title">分析库</span>
          <span class="wb-lib-count">{{ savedApps.length }}</span>
        </div>

        <div class="wb-tab-divider" />

        <div
          v-for="tab in tabs"
          :key="tab.id"
          class="wb-tab-item"
          :class="{ active: activeTabId === tab.id }"
          @click="activeTabId = tab.id"
          @mousedown.middle.prevent="closeTab(tab.id)"
          @dblclick="startRename(tab)"
        >
          <span class="wb-tab-badge" :class="tab.mode === 'sql' ? 'sql' : 'olap'">
            {{ tab.mode === 'sql' ? 'SQL' : 'OLAP' }}
          </span>
          <a-input
            v-if="editingTabId === tab.id"
            v-model="editingTitle"
            size="mini"
            style="width: 118px"
            @blur="commitRename(tab)"
            @press-enter="commitRename(tab)"
            @keydown.esc.prevent="editingTabId = ''"
            @click.stop
          />
          <span v-else class="wb-tab-title" :title="`${tab.title}（双击重命名，中键关闭）`">{{ tab.title }}</span>
          <button
            v-if="tabs.length > 1"
            type="button"
            class="wb-tab-close"
            title="关闭标签页"
            @click.stop="closeTab(tab.id)"
          >×</button>
        </div>

        <button type="button" class="wb-add-btn" title="新建独立分析标签页" @click="addTab()">
          + 新建
        </button>
      </div>

      <span class="wb-tab-hint">{{ tabs.length }}/{{ MAX_TABS }}</span>
    </div>

    <!-- 已保存分析库视图 -->
    <div v-show="activeTabId === LIBRARY_TAB_ID" class="wb-library-panel">
      <div class="dmp-card wb-lib-header">
        <div class="wb-lib-header-left">
          <div class="wb-lib-heading">
            <span class="wb-lib-title">已保存自助分析</span>
            <span class="wb-lib-sub">共 {{ savedApps.length }} 个分析视图 · 点击即可在独立标签页中打开继续探索</span>
          </div>
        </div>
        <a-space size="small" wrap>
          <a-input-search
            v-model="libKeyword"
            size="small"
            allow-clear
            placeholder="搜索名称、模型或说明..."
            style="width: 220px"
          />
          <a-select v-model="libChartFilter" size="small" style="width: 116px">
            <a-option value="ALL">全部视图</a-option>
            <a-option value="pivot">交叉透视</a-option>
            <a-option value="bar">柱状图</a-option>
            <a-option value="line">折线图</a-option>
            <a-option value="donut">环形图</a-option>
            <a-option value="combo">组合图</a-option>
            <a-option value="table">明细表</a-option>
          </a-select>
          <a-radio-group v-model="libViewMode" type="button" size="small">
            <a-radio value="card">卡片</a-radio>
            <a-radio value="table">列表</a-radio>
          </a-radio-group>
          <a-button size="small" :loading="loadingApps" @click="refreshSavedApps">刷新</a-button>
          <a-button size="small" type="primary" @click="addTab()">+ 新建空白分析</a-button>
        </a-space>
      </div>

      <a-spin :loading="loadingApps" style="width: 100%">
        <div v-if="!filteredApps.length" class="dmp-card wb-lib-empty">
          <a-empty description="未找到匹配的已保存分析">
            <a-button type="primary" size="small" @click="addTab()">新建分析页</a-button>
          </a-empty>
        </div>

        <!-- 卡片视图 -->
        <div v-else-if="libViewMode === 'card'" class="wb-lib-grid">
          <div
            v-for="app in filteredApps"
            :key="app.id"
            class="dmp-card wb-app-card"
            @click="openSavedAppInTab(app)"
          >
            <div class="wb-app-card-head">
              <div class="wb-app-card-title-row">
                <span class="wb-app-name" :title="app.name">{{ app.name }}</span>
                <a-tag v-if="app.builtin" size="small" bordered>内置</a-tag>
              </div>
              <a-tag size="small" color="arcoblue" bordered>{{ chartTypeLabel(app.chartType) }}</a-tag>
            </div>
            <div class="wb-app-desc">{{ app.description || '基于语义模型保存的多维自助分析视图' }}</div>
            <div class="wb-app-meta">
              <span class="wb-meta-chip">模型：{{ app.modelCode }}</span>
              <span class="wb-meta-chip">维度 {{ (app.rowDims?.length || 0) + (app.colDims?.length || 0) }} · 指标 {{ app.metrics?.length || 0 }}</span>
              <span v-if="app.updatedAt" class="wb-meta-time">{{ formatDateText(app.updatedAt) }}</span>
            </div>
            <div class="wb-app-actions" @click.stop>
              <a-space size="mini">
                <a-button size="mini" type="primary" @click="openSavedAppInTab(app)">打开分析</a-button>
                <a-button v-if="app.shortCode" size="mini" @click="copyAppShareLink(app)">复制链接</a-button>
                <a-popconfirm
                  v-if="!app.builtin"
                  content="确定删除该已保存分析吗？"
                  @ok="handleDeleteApp(app)"
                >
                  <a-button size="mini" type="text" status="danger">删除</a-button>
                </a-popconfirm>
              </a-space>
            </div>
          </div>
        </div>

        <!-- 列表视图 -->
        <div v-else class="dmp-card wb-lib-table-card">
          <a-table
            :data="filteredApps"
            :pagination="false"
            size="small"
            :bordered="{ wrapper: false, cell: false }"
          >
            <template #columns>
              <a-table-column title="分析名称" :width="240">
                <template #cell="{ record }">
                  <a class="wb-table-link" @click="openSavedAppInTab(record)">{{ record.name }}</a>
                  <a-tag v-if="record.builtin" size="small" bordered style="margin-left: 6px">内置</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="视图类型" :width="100">
                <template #cell="{ record }">
                  <a-tag size="small" color="arcoblue" bordered>{{ chartTypeLabel(record.chartType) }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="语义模型" data-index="modelCode" :width="150" />
              <a-table-column title="维度 / 指标" :width="140">
                <template #cell="{ record }">
                  {{ (record.rowDims?.length || 0) + (record.colDims?.length || 0) }} 维度 / {{ record.metrics?.length || 0 }} 指标
                </template>
              </a-table-column>
              <a-table-column title="说明" ellipsis tooltip>
                <template #cell="{ record }">
                  <span class="wb-table-muted">{{ record.description || '-' }}</span>
                </template>
              </a-table-column>
              <a-table-column title="更新时间" :width="130">
                <template #cell="{ record }">
                  <span class="wb-table-muted">{{ formatDateText(record.updatedAt) }}</span>
                </template>
              </a-table-column>
              <a-table-column title="操作" :width="170" align="right">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button size="mini" type="text" @click="openSavedAppInTab(record)">打开</a-button>
                    <a-button v-if="record.shortCode" size="mini" type="text" @click="copyAppShareLink(record)">链接</a-button>
                    <a-popconfirm
                      v-if="!record.builtin"
                      content="确定删除该已保存分析吗？"
                      @ok="handleDeleteApp(record)"
                    >
                      <a-button size="mini" type="text" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>
      </a-spin>
    </div>

    <!-- 独立多实例分析画布（v-show 保持切换零重载、状态完全隔离） -->
    <div v-for="tab in tabs" :key="tab.id" v-show="activeTabId === tab.id">
      <AdhocAnalysisView
        :initial-app="tab.initialApp"
        :allow-hash-restore="tab.allowHashRestore"
        @navigate="emit('navigate', $event)"
        @mode-change="tab.mode = $event"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import AdhocAnalysisView from './AdhocAnalysisView.vue';
import { dmpApi } from '../api/client';
import {
  deleteDataAppRemote,
  loadDataApps,
  loadDataAppsRemote,
  type SavedDataApp,
} from '../utils/dataAppsStore';

interface AnalysisTab {
  id: string;
  title: string;
  mode: 'olap' | 'sql';
  initialApp?: SavedDataApp | null;
  allowHashRestore?: boolean;
}

const MAX_TABS = 8;
const LIBRARY_TAB_ID = '__library__';

const props = defineProps<{ initialApp?: SavedDataApp | null }>();
const emit = defineEmits<{ (e: 'navigate', menu: string): void }>();

let tabSeq = 1;
const tabs = ref<AnalysisTab[]>([
  {
    id: `tab_${Date.now()}_${tabSeq}`,
    title: props.initialApp?.name || '分析页 1',
    mode: 'olap',
    initialApp: props.initialApp || null,
    allowHashRestore: true,
  },
]);
const activeTabId = ref(tabs.value[0].id);

const editingTabId = ref('');
const editingTitle = ref('');

// 分析库状态
const savedApps = ref<SavedDataApp[]>(loadDataApps());
const loadingApps = ref(false);
const libKeyword = ref('');
const libChartFilter = ref('ALL');
const libViewMode = ref<'card' | 'table'>('card');

const filteredApps = computed(() => {
  const kw = libKeyword.value.trim().toLowerCase();
  return savedApps.value.filter((app) => {
    if (libChartFilter.value !== 'ALL' && app.chartType !== libChartFilter.value) {
      return false;
    }
    if (!kw) return true;
    return (
      (app.name || '').toLowerCase().includes(kw) ||
      (app.description || '').toLowerCase().includes(kw) ||
      (app.modelCode || '').toLowerCase().includes(kw)
    );
  });
});

function chartTypeLabel(type?: string): string {
  const map: Record<string, string> = {
    pivot: '交叉透视',
    bar: '柱状图',
    line: '折线图',
    donut: '环形图',
    combo: '组合图',
    table: '明细表',
  };
  return map[type || ''] || '多维分析';
}

function formatDateText(val?: string): string {
  if (!val) return '-';
  return String(val).slice(0, 16).replace('T', ' ');
}

async function refreshSavedApps() {
  loadingApps.value = true;
  try {
    savedApps.value = await loadDataAppsRemote(dmpApi);
  } finally {
    loadingApps.value = false;
  }
}

function openLibraryTab() {
  activeTabId.value = LIBRARY_TAB_ID;
  refreshSavedApps();
}

function openSavedAppInTab(app: SavedDataApp) {
  const existing = tabs.value.find((t) => t.initialApp?.id === app.id);
  if (existing) {
    activeTabId.value = existing.id;
    return;
  }
  addTab(app);
}

async function copyAppShareLink(app: SavedDataApp) {
  if (!app.shortCode) return;
  const url = `${window.location.origin}${window.location.pathname}#/adhoc?s=${app.shortCode}`;
  try {
    await navigator.clipboard.writeText(url);
    Message.success(`已复制「${app.name}」分析短链`);
  } catch {
    Message.info(url);
  }
}

async function handleDeleteApp(app: SavedDataApp) {
  savedApps.value = await deleteDataAppRemote(dmpApi, app.id);
  Message.success(`已删除分析「${app.name}」`);
}

function addTab(app?: SavedDataApp | null) {
  if (tabs.value.length >= MAX_TABS) {
    Message.warning(`最多同时打开 ${MAX_TABS} 个分析标签页`);
    return;
  }
  tabSeq += 1;
  const newTab: AnalysisTab = {
    id: `tab_${Date.now()}_${tabSeq}`,
    title: app?.name || `分析页 ${tabSeq}`,
    mode: 'olap',
    initialApp: app || null,
    allowHashRestore: false,
  };
  tabs.value.push(newTab);
  activeTabId.value = newTab.id;
}

function closeTab(id: string) {
  if (tabs.value.length <= 1) return;
  const idx = tabs.value.findIndex((t) => t.id === id);
  if (idx < 0) return;
  tabs.value.splice(idx, 1);
  if (activeTabId.value === id) {
    activeTabId.value = tabs.value[Math.max(0, idx - 1)].id;
  }
}

function startRename(tab: AnalysisTab) {
  editingTabId.value = tab.id;
  editingTitle.value = tab.title;
}

function commitRename(tab: AnalysisTab) {
  const val = editingTitle.value.trim();
  if (val) tab.title = val;
  editingTabId.value = '';
}

watch(
  () => props.initialApp,
  (app) => {
    if (!app) return;
    openSavedAppInTab(app);
  }
);

onMounted(() => {
  refreshSavedApps();
});
</script>

<style scoped>
.wb-tab-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 8px;
  padding: 4px 8px;
  border-radius: 8px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
}
.wb-tabs-scroll {
  display: flex;
  align-items: center;
  gap: 6px;
  overflow-x: auto;
  flex: 1;
}
.wb-tab-divider {
  width: 1px;
  height: 18px;
  background: var(--dmp-border);
  flex-shrink: 0;
  margin: 0 2px;
}
.wb-tab-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: 7px;
  border: 1px solid transparent;
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text-secondary);
  font-size: 12.5px;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.14s ease;
}
.wb-tab-item:hover {
  border-color: var(--dmp-border);
  color: var(--dmp-text);
}
.wb-tab-item.active {
  background: var(--dmp-surface);
  border-color: var(--dmp-border-strong);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.05);
  color: var(--dmp-text);
  font-weight: 600;
}
.wb-lib-count {
  font-size: 11px;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--dmp-surface-hover);
  color: var(--dmp-text-secondary);
  font-weight: 600;
}
.wb-tab-badge {
  font-size: 10px;
  font-weight: 600;
  padding: 1px 5px;
  border-radius: 4px;
  letter-spacing: 0.2px;
}
.wb-tab-badge.lib {
  background: rgba(37, 99, 235, 0.1);
  color: var(--dmp-accent, #2563eb);
}
.wb-tab-badge.olap {
  background: var(--dmp-accent-soft);
  color: var(--dmp-accent);
}
.wb-tab-badge.sql {
  background: var(--dmp-surface-hover);
  color: var(--dmp-text-secondary);
}
.wb-tab-title {
  max-width: 150px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.wb-tab-close {
  border: none;
  background: transparent;
  color: inherit;
  opacity: 0.45;
  cursor: pointer;
  padding: 0 2px;
  font-size: 14px;
  line-height: 1;
}
.wb-tab-close:hover {
  opacity: 1;
  color: #dc2626;
}
.wb-add-btn {
  border: 1px solid var(--dmp-border);
  background: transparent;
  color: var(--dmp-text-secondary);
  font-size: 12px;
  padding: 4px 10px;
  border-radius: 6px;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.14s ease;
}
.wb-add-btn:hover {
  border-color: var(--dmp-accent);
  color: var(--dmp-accent);
  background: var(--dmp-accent-soft);
}
.wb-tab-hint {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  opacity: 0.7;
  white-space: nowrap;
}
.wb-library-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.wb-lib-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 14px 16px;
}
.wb-lib-heading {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.wb-lib-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--dmp-text);
}
.wb-lib-sub {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.wb-lib-empty {
  padding: 48px 16px;
  text-align: center;
}
.wb-lib-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(310px, 1fr));
  gap: 12px;
}
.wb-app-card {
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  cursor: pointer;
  transition: border-color 0.15s ease, box-shadow 0.15s ease, transform 0.15s ease;
}
.wb-app-card:hover {
  border-color: var(--dmp-accent, #2563eb);
  box-shadow: 0 4px 14px rgba(15, 23, 42, 0.06);
  transform: translateY(-1px);
}
.wb-app-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}
.wb-app-card-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.wb-app-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.wb-app-desc {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  line-height: 1.5;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 36px;
}
.wb-app-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.wb-meta-chip {
  padding: 2px 7px;
  border-radius: 4px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
}
.wb-meta-time {
  margin-left: auto;
  font-variant-numeric: tabular-nums;
}
.wb-app-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  padding-top: 8px;
  border-top: 1px solid var(--dmp-border);
}
.wb-lib-table-card {
  padding: 10px 12px;
}
.wb-table-link {
  color: var(--dmp-text);
  font-weight: 600;
  cursor: pointer;
}
.wb-table-link:hover {
  color: var(--dmp-accent, #2563eb);
}
.wb-table-muted {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
</style>
