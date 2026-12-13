<template>
  <div class="cr-widget">
    <!-- 顶部轻工具栏：多 Sheet 切换 + 分页 + 导出 + 跳转报表中心 -->
    <div v-if="showToolbar && activePage" class="cr-widget-bar">
      <div class="cr-bar-left">
        <div v-if="sheets.length > 1" class="cr-sheet-tabs">
          <button
            v-for="s in sheets"
            :key="s.sheetId || s.index"
            type="button"
            class="cr-sheet-tab"
            :class="{ active: currentSheetIndex === s.index }"
            @click="switchSheet(s.index)"
          >
            {{ s.name }}
          </button>
        </div>
        <span class="cr-meta-text">
          {{ activePage.totalRows ?? rows.length }} 行 · {{ activePage.totalCols ?? 0 }} 列
          <template v-if="activePage.truncated">（已截断）</template>
        </span>
      </div>

      <div class="cr-bar-right">
        <template v-if="totalPages > 1">
          <a-button
            size="mini"
            type="text"
            :disabled="currentPageNo <= 1 || innerLoading"
            @click="goPage(currentPageNo - 1)"
          >
            ‹
          </a-button>
          <span class="cr-page-ind">{{ currentPageNo }}/{{ totalPages }}</span>
          <a-button
            size="mini"
            type="text"
            :disabled="currentPageNo >= totalPages || innerLoading"
            @click="goPage(currentPageNo + 1)"
          >
            ›
          </a-button>
        </template>

        <template v-if="showExport">
          <a-button size="mini" type="text" :loading="exporting === 'XLSX'" @click="doExport('XLSX')">
            Excel
          </a-button>
          <a-button size="mini" type="text" :loading="exporting === 'PDF'" @click="doExport('PDF')">
            PDF
          </a-button>
        </template>

        <a-button size="mini" type="text" @click="openInReportCenter">
          详情 ↗
        </a-button>
      </div>
    </div>

    <!-- 报表网格渲染区 -->
    <a-spin :loading="innerLoading" class="cr-table-spin">
      <div v-if="rows.length" class="cr-table-scroll">
        <table class="cr-grid-table" :class="{ 'is-compact': compactDensity }">
          <tbody>
            <tr v-for="(row, rIdx) in rows" :key="rIdx">
              <template v-for="(cell, cIdx) in row" :key="cIdx">
                <td
                  v-if="!cell?.hidden"
                  :rowspan="cell.rowSpan && cell.rowSpan > 1 ? cell.rowSpan : undefined"
                  :colspan="cell.colSpan && cell.colSpan > 1 ? cell.colSpan : undefined"
                  :class="cellClass(cell)"
                  :style="cellInlineStyle(cell)"
                >
                  <!-- 斜线表头 -->
                  <div v-if="cell.style?.diagonal" class="cr-diag-cell">
                    <svg class="cr-diag-svg" viewBox="0 0 100 100" preserveAspectRatio="none">
                      <line x1="0" y1="0" x2="100" y2="100" stroke="currentColor" stroke-width="1.2" opacity="0.45" />
                    </svg>
                    <span class="cr-diag-tr">{{ diagonalParts(cell).topRight }}</span>
                    <span class="cr-diag-bl">{{ diagonalParts(cell).bottomLeft }}</span>
                  </div>

                  <!-- 钻取超链接 -->
                  <a
                    v-else-if="cell.widgetData?.type === 'DRILL_LINK' && cell.widgetData?.url"
                    href="javascript:void(0)"
                    class="cr-drill-link"
                    :title="cell.widgetData.tooltip || '点击钻取查看明细'"
                    @click.stop="handleDrillClick(cell.widgetData.url)"
                  >
                    {{ cell.text }}
                  </a>

                  <!-- 迷你条形图 (SPARKLINE) -->
                  <div v-else-if="cell.widgetData?.type === 'SPARKLINE'" class="cr-spark-cell">
                    <div class="cr-spark-track">
                      <div
                        class="cr-spark-bar"
                        :style="{
                          width: `${Math.min(100, Math.max(2, Number(cell.widgetData.ratio || 0)))}%`,
                          backgroundColor: cell.widgetData.barColor || '#165dff',
                        }"
                      />
                    </div>
                    <span class="cr-spark-val">{{ cell.text }}</span>
                  </div>

                  <!-- 普通文本 -->
                  <template v-else>{{ cell.text }}</template>
                </td>
              </template>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="cr-empty">
        暂无报表数据，请检查绑定报表或筛选条件
      </div>
    </a-spin>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../../api/client';
import type { DashboardWidgetInstance, WidgetDataState } from '../core/types';

const REPORT_ADMIN_HEADERS = { 'X-User-Id': 'data_team', 'X-User-Role': 'admin' };

const props = defineProps<{
  widget: DashboardWidgetInstance;
  dataState: WidgetDataState;
}>();

const localPage = ref<any | null>(null);
const innerLoading = ref(false);
const currentSheetIndex = ref<number>(Number(props.widget.props?.sheetIndex ?? 0));
const currentPageNo = ref<number>(1);
const exporting = ref<'' | 'XLSX' | 'PDF'>('');

// 当父级数据刷新（全局筛选、跨图联动或手动刷新）时重置本地翻页/Sheet缓存
watch(
  () => props.dataState.reportPage,
  (nextPage) => {
    localPage.value = nextPage || null;
    currentSheetIndex.value = Number(props.widget.props?.sheetIndex ?? 0);
    currentPageNo.value = Number(nextPage?.pageNo || 1);
  },
  { immediate: true }
);

const activePage = computed(() => localPage.value || props.dataState.reportPage || null);
const rows = computed<any[][]>(() => activePage.value?.rows || []);
const sheets = computed<Array<{ index: number; sheetId?: string; name: string }>>(
  () => activePage.value?.sheets || []
);
const totalPages = computed(() => Number(activePage.value?.totalPages || 1));

const showToolbar = computed(() => props.widget.props?.showToolbar !== false);
const showExport = computed(() => props.widget.props?.showExport !== false);
const compactDensity = computed(() => props.widget.props?.compactDensity !== false);

async function reloadLocal(sheetIdx: number, pageNo: number) {
  const ds = props.widget.dataSource;
  if (!ds || ds.kind !== 'REPORT_DEF') return;
  const shortCode = ds.shortCode?.trim();
  const reportId = ds.refId?.trim();
  if (!shortCode && !reportId) return;

  innerLoading.value = true;
  try {
    const body = {
      params: props.dataState.reportParams || {},
      sheetIndex: sheetIdx,
      pageNo,
      pageSize: Number(props.widget.props?.pageSize ?? 30),
    };
    const res = shortCode
      ? await dmpApi.renderPublishedReport(shortCode, body, REPORT_ADMIN_HEADERS)
      : await dmpApi.renderReportDraft(reportId!, body, REPORT_ADMIN_HEADERS);
    localPage.value = res;
    currentSheetIndex.value = sheetIdx;
    currentPageNo.value = Number(res?.pageNo || pageNo);
  } catch (e: any) {
    Message.error(e?.message || '切换报表页面失败');
  } finally {
    innerLoading.value = false;
  }
}

function switchSheet(sheetIdx: number) {
  if (sheetIdx === currentSheetIndex.value || innerLoading.value) return;
  reloadLocal(sheetIdx, 1);
}

function goPage(pageNo: number) {
  if (pageNo < 1 || pageNo > totalPages.value || innerLoading.value) return;
  reloadLocal(currentSheetIndex.value, pageNo);
}

async function doExport(format: 'XLSX' | 'PDF') {
  const ds = props.widget.dataSource;
  if (!ds || ds.kind !== 'REPORT_DEF') return;
  exporting.value = format;
  try {
    await dmpApi.exportReportFile(
      {
        format,
        shortCode: ds.shortCode?.trim() || undefined,
        reportId: ds.refId?.trim() || undefined,
        fileName: props.widget.title || 'dashboard-report',
        params: props.dataState.reportParams || {},
      },
      REPORT_ADMIN_HEADERS
    );
    Message.success(`已导出 ${format} 文件`);
  } catch (e: any) {
    Message.error(e?.message || `导出 ${format} 失败`);
  } finally {
    exporting.value = '';
  }
}

function openInReportCenter() {
  const shortCode = props.widget.dataSource?.shortCode?.trim();
  if (shortCode) {
    window.location.hash = `#/reports?r=${encodeURIComponent(shortCode)}`;
  } else {
    window.location.hash = '#/reports';
  }
}

function handleDrillClick(url: string) {
  if (!url) return;
  if (url.startsWith('#/')) {
    window.location.hash = url;
  } else {
    window.open(url, '_blank', 'noopener,noreferrer');
  }
}

function diagonalParts(cell: any): { topRight: string; bottomLeft: string } {
  if (cell?.widgetData?.topRight || cell?.widgetData?.bottomLeft) {
    return {
      topRight: cell.widgetData.topRight || '',
      bottomLeft: cell.widgetData.bottomLeft || '',
    };
  }
  const parts = String(cell?.text || '').split('\\');
  return {
    bottomLeft: (parts[0] || '').trim(),
    topRight: (parts[1] || '').trim(),
  };
}

function cellClass(cell: any) {
  return {
    'cr-cell-bold': Boolean(cell?.style?.bold),
    'cr-alert-low': cell?.alertClass === 'alert-low',
    'cr-alert-high': cell?.alertClass === 'alert-high',
    'cr-cell-diag': Boolean(cell?.style?.diagonal),
  };
}

function cellInlineStyle(cell: any): Record<string, string> {
  const st: Record<string, string> = {};
  const cs = cell?.style || {};
  if (cs.align) st.textAlign = cs.align;
  if (cs.fontSize) st.fontSize = `${Math.max(11, Math.min(18, Number(cs.fontSize) - 1))}px`;
  if (cs.bg) st.backgroundColor = cs.bg;
  if (cs.color) st.color = cs.color;
  return st;
}
</script>

<style scoped>
.cr-widget {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  gap: 6px;
}
.cr-widget-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding-bottom: 4px;
  border-bottom: 1px solid var(--dmp-border, #e5e6eb);
  flex-shrink: 0;
}
.cr-bar-left,
.cr-bar-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.cr-sheet-tabs {
  display: inline-flex;
  gap: 4px;
}
.cr-sheet-tab {
  border: 1px solid var(--dmp-border, #e5e6eb);
  background: transparent;
  color: var(--dmp-text-secondary, #4e5969);
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 4px;
  cursor: pointer;
  transition: all 0.15s;
}
.cr-sheet-tab:hover {
  border-color: #165dff;
  color: #165dff;
}
.cr-sheet-tab.active {
  background: rgba(22, 93, 255, 0.1);
  border-color: #165dff;
  color: #165dff;
  font-weight: 600;
}
.cr-meta-text,
.cr-page-ind {
  font-size: 11px;
  color: var(--dmp-text-secondary, #86909c);
  font-variant-numeric: tabular-nums;
}
.cr-table-spin {
  flex: 1;
  min-height: 0;
  width: 100%;
  display: flex;
  flex-direction: column;
}
.cr-table-spin :deep(.arco-spin-children) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.cr-table-scroll {
  flex: 1;
  min-height: 0;
  overflow: auto;
  border: 1px solid var(--dmp-border, #e5e6eb);
  border-radius: 4px;
}
.cr-grid-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
  color: var(--dmp-text, #1d2129);
  font-variant-numeric: tabular-nums;
}
.cr-grid-table td {
  border: 1px solid var(--dmp-border, #e5e6eb);
  padding: 6px 8px;
  white-space: nowrap;
  line-height: 1.35;
}
.cr-grid-table.is-compact td {
  padding: 4px 7px;
  font-size: 11.5px;
}
.cr-cell-bold {
  font-weight: 600;
}
.cr-alert-low {
  background-color: rgba(245, 63, 63, 0.12) !important;
  color: #cb2634 !important;
  font-weight: 600;
}
.cr-alert-high {
  background-color: rgba(0, 180, 42, 0.12) !important;
  color: #009a29 !important;
  font-weight: 600;
}
.cr-cell-diag {
  position: relative;
  padding: 0 !important;
  min-width: 96px;
  height: 38px;
}
.cr-diag-cell {
  position: relative;
  width: 100%;
  height: 100%;
  min-height: 36px;
}
.cr-diag-svg {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  pointer-events: none;
}
.cr-diag-tr {
  position: absolute;
  top: 2px;
  right: 5px;
  font-size: 10.5px;
  line-height: 1.1;
}
.cr-diag-bl {
  position: absolute;
  bottom: 2px;
  left: 5px;
  font-size: 10.5px;
  line-height: 1.1;
}
.cr-drill-link {
  color: #165dff;
  text-decoration: underline;
  text-underline-offset: 2px;
  cursor: pointer;
}
.cr-drill-link:hover {
  color: #0e42d2;
}
.cr-spark-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 92px;
}
.cr-spark-track {
  flex: 1;
  height: 7px;
  background: rgba(134, 144, 156, 0.18);
  border-radius: 99px;
  overflow: hidden;
}
.cr-spark-bar {
  height: 100%;
  border-radius: 99px;
}
.cr-spark-val {
  font-size: 11px;
  white-space: nowrap;
}
.cr-empty {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--dmp-text-secondary, #86909c);
  font-size: 12px;
  padding: 16px;
}
</style>
