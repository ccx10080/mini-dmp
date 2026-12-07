<template>
  <div class="cr-page">
    <!-- 顶部全局工具栏 -->
    <div class="dmp-card cr-top-bar no-print">
      <a-space wrap size="small">
        <a-select v-model="activeTemplateId" size="small" style="width: 230px" @change="selectTemplate">
          <a-option v-for="t in templates" :key="t.id" :value="t.id">{{ t.name }}</a-option>
        </a-select>
        <a-radio-group v-model="viewMode" type="button" size="small" @change="onViewModeChange">
          <a-radio value="preview">运行预览</a-radio>
          <a-radio value="design">可视化设计器</a-radio>
        </a-radio-group>
        <a-button size="small" @click="createBlankReport">+ 新建空白报表</a-button>
      </a-space>

      <a-space wrap size="small">
        <a-button size="small" :loading="loadingData" @click="runPreview">刷新数据</a-button>
        <a-button size="small" status="success" @click="saveCurrentTemplate">保存模板</a-button>
        <a-button size="small" type="outline" @click="exportExcel">导出 Excel (.xls)</a-button>
        <a-button size="small" type="primary" @click="printReport">A4 打印 / 另存 PDF</a-button>
        <a-popconfirm
          v-if="activeTemplate && !activeTemplate.builtin"
          content="确认删除该自定义报表模板？"
          @ok="removeCurrentTemplate"
        >
          <a-button size="small" status="danger">删</a-button>
        </a-popconfirm>
      </a-space>
    </div>

    <!-- ==================== 模式 1：运行预览（公文版式 + 实时数据扩展） ==================== -->
    <div v-if="viewMode === 'preview'" class="dmp-card cr-preview-paper">
      <div class="cr-paper-meta">
        <span>制表单位：<b>{{ activeTemplate.orgName || 'mini-dmp 数据中台' }}</b></span>
        <span>统计周期：<b>{{ activeTemplate.periodLabel || '当期' }}</b></span>
        <span>制表人：<b>{{ activeTemplate.author || 'admin' }}</b></span>
      </div>

      <a-spin :loading="loadingData" style="width: 100%">
        <div class="cr-table-scroll">
          <table class="cr-report-table">
            <tbody>
              <tr v-for="(row, rIdx) in renderedGrid" :key="rIdx">
                <template v-for="(cell, cIdx) in row" :key="`${rIdx}-${cIdx}`">
                  <td
                    v-if="!cell.hidden"
                    :rowspan="cell.rowSpan"
                    :colspan="cell.colSpan"
                    class="cr-cell"
                    :class="[cell.alertClass, { 'cr-diagonal': cell.style.diagonal }]"
                    :style="previewCellStyle(cell)"
                  >
                    <template v-if="cell.style.diagonal && cell.text.includes('\\')">
                      <span class="diag-top">{{ cell.text.split('\\')[1]?.trim() }}</span>
                      <span class="diag-bottom">{{ cell.text.split('\\')[0]?.trim() }}</span>
                    </template>
                    <template v-else>{{ cell.text }}</template>
                  </td>
                </template>
              </tr>
            </tbody>
          </table>
        </div>
      </a-spin>

      <div class="cr-paper-footer">
        <span>数据引擎：DuckDB 实时计算 · 支持双向父子格扩展与公式求值</span>
        <span>打印 / 生成时间：{{ lastRunTime }}</span>
      </div>
    </div>

    <!-- ==================== 模式 2：100% 自研类 Excel 网格设计器 ==================== -->
    <div v-else class="cr-designer-layout no-print">
      <!-- 左侧：类 Excel 网格画布 -->
      <div class="dmp-card cr-designer-canvas">
        <!-- 格式与网格操作条 -->
        <div class="cr-format-bar">
          <a-space wrap size="mini">
            <a-tag color="arcoblue" bordered>{{ selectionLabel }}</a-tag>
            <a-button size="mini" type="outline" @click="mergeSelection">合并单元格</a-button>
            <a-button size="mini" @click="splitSelection">拆分</a-button>
            <a-divider direction="vertical" />
            <a-button size="mini" :type="selectedCell.style?.bold ? 'primary' : 'secondary'" @click="toggleStyleBold">
              <b>B</b>
            </a-button>
            <a-radio-group
              :model-value="selectedCell.style?.align || 'left'"
              type="button"
              size="mini"
              @change="setStyleAlign($event as any)"
            >
              <a-radio value="left">左</a-radio>
              <a-radio value="center">中</a-radio>
              <a-radio value="right">右</a-radio>
            </a-radio-group>
            <a-select
              :model-value="selectedCell.style?.format || 'general'"
              size="mini"
              style="width: 90px"
              @change="setStyleFormat($event as any)"
            >
              <a-option value="general">常规</a-option>
              <a-option value="number">千分位</a-option>
              <a-option value="currency">货币 ¥</a-option>
              <a-option value="percent">百分比 %</a-option>
            </a-select>
            <a-button size="mini" :type="selectedCell.style?.diagonal ? 'primary' : 'secondary'" @click="toggleDiagonal">
              斜线表头
            </a-button>
            <a-divider direction="vertical" />
            <span class="bg-dots">
              <button
                v-for="bg in BG_SWATCHES"
                :key="bg"
                type="button"
                class="bg-dot"
                :style="{ background: bg || '#ffffff' }"
                :title="bg || '清除底色'"
                @click="setStyleBg(bg)"
              />
            </span>
            <a-divider direction="vertical" />
            <a-button size="mini" @click="addRow">+ 行</a-button>
            <a-button size="mini" @click="addCol">+ 列</a-button>
          </a-space>
        </div>

        <!-- 公式编辑栏 -->
        <div class="cr-formula-bar">
          <span class="fx-badge">fx</span>
          <a-input
            v-model="selectedCell.value"
            size="small"
            placeholder="输入文本、字段绑定 ${ds1.field} 或公式 =SUM(B4) / =C4/E4"
            style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
          />
        </div>

        <!-- 自由网格画布（支持鼠标拖拽框选多格） -->
        <div class="cr-grid-wrap" @mouseup="isSelecting = false">
          <table class="cr-design-table">
            <thead>
              <tr>
                <th class="cr-corner-th">#</th>
                <th v-for="c in activeTemplate.cols" :key="c" class="cr-col-th">{{ colIndexToLetter(c - 1) }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in activeTemplate.rows" :key="r">
                <td class="cr-row-th">{{ r }}</td>
                <template v-for="c in activeTemplate.cols" :key="`${r}-${c}`">
                  <td
                    v-if="!getCell(r - 1, c - 1).hidden"
                    :rowspan="getCell(r - 1, c - 1).rowSpan || 1"
                    :colspan="getCell(r - 1, c - 1).colSpan || 1"
                    class="cr-design-td"
                    :class="{
                      selected: isInSelection(r - 1, c - 1),
                      anchor: sel.r1 === r - 1 && sel.c1 === c - 1,
                    }"
                    :style="designCellStyle(getCell(r - 1, c - 1))"
                    @mousedown="startSelect(r - 1, c - 1)"
                    @mouseenter="extendSelect(r - 1, c - 1)"
                  >
                    <div class="design-cell-inner">
                      <span v-if="getCell(r - 1, c - 1).expand === 'down'" class="exp-badge down" title="向下扩展">↓</span>
                      <span v-else-if="getCell(r - 1, c - 1).expand === 'right'" class="exp-badge right" title="向右扩展">→</span>
                      <span v-else-if="String(getCell(r - 1, c - 1).value || '').startsWith('=')" class="exp-badge fx" title="公式">fx</span>
                      <span class="cell-txt">{{ getCell(r - 1, c - 1).value }}</span>
                    </div>
                  </td>
                </template>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- 右侧：单元格属性 + 数据集字段绑定面板 -->
      <div class="dmp-card cr-designer-props">
        <a-tabs default-active-key="cell" size="small" type="rounded">
          <a-tab-pane key="cell" title="单元格属性">
            <a-form :model="selectedCell" layout="vertical" size="small">
              <a-form-item :label="`当前格 (${cellRefLabel(sel.r1, sel.c1)}) 扩展方向`">
                <a-radio-group
                  :model-value="selectedCell.expand || 'none'"
                  type="button"
                  size="mini"
                  @change="selectedCell.expand = $event as any"
                >
                  <a-radio value="none">不扩展</a-radio>
                  <a-radio value="down">向下 ↓</a-radio>
                  <a-radio value="right">向右 →</a-radio>
                </a-radio-group>
              </a-form-item>

              <a-form-item v-if="selectedCell.expand === 'down'" label="分组纵向合并">
                <a-switch v-model="selectedCell.mergeSame" size="small" />
                <span style="margin-left: 8px; font-size: 11.5px; color: var(--dmp-text-secondary)">
                  相邻相同值自动合并单元格
                </span>
              </a-form-item>

              <a-form-item v-if="selectedCell.expand === 'none'" label="交叉聚合方式（绑定指标时生效）">
                <a-select :model-value="selectedCell.agg || 'SUM'" size="mini" @change="selectedCell.agg = $event as any">
                  <a-option value="SUM">SUM（求和）</a-option>
                  <a-option value="AVG">AVG（均值）</a-option>
                  <a-option value="COUNT">COUNT（计数）</a-option>
                  <a-option value="FIRST">FIRST（首值）</a-option>
                </a-select>
              </a-form-item>

              <a-divider style="margin: 10px 0" />

              <div class="prop-sub-title">快捷插入数据集字段</div>
              <div v-for="ds in activeTemplate.datasets" :key="ds.id" style="margin-bottom: 10px">
                <div style="font-size: 11.5px; font-weight: 600; margin-bottom: 5px; color: var(--dmp-text-secondary)">
                  {{ ds.id }} · {{ ds.name }}
                </div>
                <a-space wrap size="mini">
                  <a-tag
                    v-for="col in (datasetFields[ds.id] || [])"
                    :key="col"
                    size="small"
                    color="arcoblue"
                    style="cursor: pointer"
                    @click="selectedCell.value = `\${${ds.id}.${col}}`"
                  >
                    {{ col }}
                  </a-tag>
                </a-space>
              </div>

              <a-divider style="margin: 10px 0" />

              <div class="prop-sub-title">条件预警（红绿高亮）</div>
              <a-form-item>
                <a-switch
                  :model-value="Boolean(selectedCell.alert?.enabled)"
                  size="small"
                  @change="toggleAlert($event as boolean)"
                />
                <span style="margin-left: 8px; font-size: 12px">启用数值预警着色</span>
              </a-form-item>
              <a-row v-if="selectedCell.alert?.enabled" :gutter="8">
                <a-col :span="12">
                  <a-form-item label="低于标红 (<)">
                    <a-input-number v-model="selectedCell.alert.lowThreshold" size="mini" :step="0.1" />
                  </a-form-item>
                </a-col>
                <a-col :span="12">
                  <a-form-item label="高于标绿 (>=)">
                    <a-input-number v-model="selectedCell.alert.highThreshold" size="mini" :step="0.1" />
                  </a-form-item>
                </a-col>
              </a-row>
            </a-form>
          </a-tab-pane>

          <a-tab-pane key="meta" title="报表与数据集">
            <a-form :model="activeTemplate" layout="vertical" size="small">
              <a-form-item label="报表名称">
                <a-input v-model="activeTemplate.name" size="mini" />
              </a-form-item>
              <a-form-item label="制表单位">
                <a-input v-model="activeTemplate.orgName" size="mini" />
              </a-form-item>
              <a-form-item label="统计周期">
                <a-input v-model="activeTemplate.periodLabel" size="mini" />
              </a-form-item>

              <a-divider style="margin: 10px 0" />
              <div class="prop-sub-title">主数据集 SQL (ds1)</div>
              <a-form-item v-if="activeTemplate.datasets[0]">
                <a-textarea
                  v-model="activeTemplate.datasets[0].sql"
                  :auto-size="{ minRows: 4, maxRows: 8 }"
                  style="font-family: ui-monospace, monospace; font-size: 11.5px"
                />
              </a-form-item>
              <a-button size="mini" type="outline" long :loading="loadingData" @click="runPreview">
                刷新数据集字段并试算
              </a-button>
            </a-form>
          </a-tab-pane>
        </a-tabs>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import {
  cellKey,
  cellRefLabel,
  colIndexToLetter,
  createEmptyCell,
  deleteReportTemplate,
  evaluateReportGrid,
  exportRenderedGridToExcel,
  loadReportTemplates,
  saveReportTemplate,
  type CellStyle,
  type ChineseReportTemplate,
  type RenderedCell,
  type ReportCell,
} from '../utils/chineseReportEngine';

const BG_SWATCHES = ['', '#f0f5ff', '#e8f3ff', '#f2e8ff', '#e8ffea', '#fff7e8', '#f7f8fa'];

const templates = ref<ChineseReportTemplate[]>(loadReportTemplates());
const activeTemplateId = ref(templates.value[0]?.id || '');
const viewMode = ref<'preview' | 'design'>('preview');
const loadingData = ref(false);
const lastRunTime = ref('');

const datasetRows = reactive<Record<string, any[]>>({});
const datasetFields = reactive<Record<string, string[]>>({});
const renderedGrid = ref<RenderedCell[][]>([]);

// Selection rectangle in designer
const sel = reactive({ r1: 0, c1: 0, r2: 0, c2: 0 });
const isSelecting = ref(false);

const activeTemplate = computed<ChineseReportTemplate>(() => {
  return templates.value.find((t) => t.id === activeTemplateId.value) || templates.value[0];
});

function getCell(r: number, c: number): ReportCell {
  const k = cellKey(r, c);
  if (!activeTemplate.value.cells[k]) {
    activeTemplate.value.cells[k] = createEmptyCell();
  }
  return activeTemplate.value.cells[k];
}

const selectedCell = computed<ReportCell>(() => getCell(sel.r1, sel.c1));

const normSel = computed(() => ({
  minR: Math.min(sel.r1, sel.r2),
  maxR: Math.max(sel.r1, sel.r2),
  minC: Math.min(sel.c1, sel.c2),
  maxC: Math.max(sel.c1, sel.c2),
}));

const selectionLabel = computed(() => {
  const { minR, maxR, minC, maxC } = normSel.value;
  if (minR === maxR && minC === maxC) return cellRefLabel(minR, minC);
  return `${cellRefLabel(minR, minC)}:${cellRefLabel(maxR, maxC)}`;
});

function isInSelection(r: number, c: number) {
  const { minR, maxR, minC, maxC } = normSel.value;
  return r >= minR && r <= maxR && c >= minC && c <= maxC;
}

function startSelect(r: number, c: number) {
  sel.r1 = r;
  sel.c1 = c;
  sel.r2 = r;
  sel.c2 = c;
  isSelecting.value = true;
}

function extendSelect(r: number, c: number) {
  if (!isSelecting.value) return;
  sel.r2 = r;
  sel.c2 = c;
}

function mergeSelection() {
  const { minR, maxR, minC, maxC } = normSel.value;
  if (minR === maxR && minC === maxC) {
    Message.info('请先按住鼠标框选多个单元格再合并');
    return;
  }
  const anchor = getCell(minR, minC);
  anchor.rowSpan = maxR - minR + 1;
  anchor.colSpan = maxC - minC + 1;
  anchor.hidden = false;
  for (let r = minR; r <= maxR; r++) {
    for (let c = minC; c <= maxC; c++) {
      if (r === minR && c === minC) continue;
      const sub = getCell(r, c);
      sub.hidden = true;
      sub.rowSpan = 1;
      sub.colSpan = 1;
    }
  }
  sel.r1 = minR;
  sel.c1 = minC;
  sel.r2 = minR;
  sel.c2 = minC;
}

function splitSelection() {
  const anchor = selectedCell.value;
  const rs = anchor.rowSpan || 1;
  const cs = anchor.colSpan || 1;
  if (rs === 1 && cs === 1) return;
  anchor.rowSpan = 1;
  anchor.colSpan = 1;
  for (let r = sel.r1; r < sel.r1 + rs; r++) {
    for (let c = sel.c1; c < sel.c1 + cs; c++) {
      const sub = getCell(r, c);
      sub.hidden = false;
      sub.rowSpan = 1;
      sub.colSpan = 1;
    }
  }
}

function ensureStyle(cell: ReportCell): CellStyle {
  if (!cell.style) cell.style = { align: 'left' };
  return cell.style;
}

function toggleStyleBold() {
  const st = ensureStyle(selectedCell.value);
  st.bold = !st.bold;
}

function setStyleAlign(align: 'left' | 'center' | 'right') {
  ensureStyle(selectedCell.value).align = align;
}

function setStyleFormat(fmt: CellStyle['format']) {
  ensureStyle(selectedCell.value).format = fmt;
}

function setStyleBg(bg: string) {
  ensureStyle(selectedCell.value).bg = bg || undefined;
}

function toggleDiagonal() {
  const st = ensureStyle(selectedCell.value);
  st.diagonal = !st.diagonal;
  if (st.diagonal && !selectedCell.value.value.includes('\\')) {
    selectedCell.value.value = '行头 \\ 列头';
  }
}

function toggleAlert(enabled: boolean) {
  if (!selectedCell.value.alert) {
    selectedCell.value.alert = { enabled, lowThreshold: 0.8, highThreshold: 1.0 };
  } else {
    selectedCell.value.alert.enabled = enabled;
  }
}

function addRow() {
  activeTemplate.value.rows += 1;
}

function addCol() {
  activeTemplate.value.cols += 1;
}

function designCellStyle(cell: ReportCell) {
  return {
    fontWeight: cell.style?.bold ? 600 : 400,
    textAlign: cell.style?.align || 'left',
    background: cell.style?.bg || undefined,
    color: cell.style?.color || undefined,
  };
}

function previewCellStyle(cell: RenderedCell) {
  const st: Record<string, any> = {
    fontWeight: cell.style.bold ? 600 : 400,
    textAlign: cell.style.align || 'left',
    fontSize: cell.style.fontSize ? `${cell.style.fontSize}px` : undefined,
  };
  if (!cell.alertClass) {
    if (cell.style.bg) st.background = cell.style.bg;
    if (cell.style.color) st.color = cell.style.color;
  }
  return st;
}

async function runPreview() {
  loadingData.value = true;
  try {
    const tpl = activeTemplate.value;
    await Promise.all(
      tpl.datasets.map(async (ds) => {
        const res = await dmpApi.queryDatasource(ds.dsCode || 'ds_local_duckdb', ds.sql);
        datasetRows[ds.id] = res.rows || [];
        datasetFields[ds.id] = res.rows?.length ? Object.keys(res.rows[0]) : [];
      })
    );
    renderedGrid.value = evaluateReportGrid(tpl, datasetRows);
    lastRunTime.value = new Date().toLocaleString();
  } catch (e: any) {
    Message.error(e.message || '报表数据加载失败');
  } finally {
    loadingData.value = false;
  }
}

function onViewModeChange() {
  if (viewMode.value === 'preview') {
    runPreview();
  }
}

function selectTemplate() {
  sel.r1 = 0;
  sel.c1 = 0;
  sel.r2 = 0;
  sel.c2 = 0;
  runPreview();
}

function createBlankReport() {
  const newTpl: ChineseReportTemplate = {
    id: `rpt_${Date.now()}`,
    name: `自定义中国式报表 ${templates.value.length + 1}`,
    orgName: 'mini-dmp 数据中台',
    periodLabel: '2026年11月',
    author: 'admin',
    rows: 8,
    cols: 6,
    datasets: [
      {
        id: 'ds1',
        name: '交易日汇总宽表',
        dsCode: 'ds_local_duckdb',
        sql: 'SELECT region_name, channel, SUM(pay_amount) AS pay_amount, SUM(paid_order_cnt) AS paid_order_cnt FROM dws.dws_trade_order_1d GROUP BY 1, 2 ORDER BY 1, 2',
      },
    ],
    cells: {
      '0,0': {
        value: '自定义经营分析报表',
        rowSpan: 1,
        colSpan: 6,
        style: { bold: true, align: 'center', fontSize: 16, bg: '#f0f5ff' },
      },
      '0,1': { value: '', hidden: true },
      '0,2': { value: '', hidden: true },
      '0,3': { value: '', hidden: true },
      '0,4': { value: '', hidden: true },
      '0,5': { value: '', hidden: true },
    },
    updatedAt: new Date().toISOString().slice(0, 10),
  };
  templates.value = saveReportTemplate(newTpl);
  activeTemplateId.value = newTpl.id;
  viewMode.value = 'design';
  runPreview();
  Message.success('已创建空白报表模板，可自由拖拽框选合并与绑定字段');
}

function saveCurrentTemplate() {
  activeTemplate.value.updatedAt = new Date().toISOString().slice(0, 10);
  templates.value = saveReportTemplate(JSON.parse(JSON.stringify(activeTemplate.value)));
  Message.success(`报表模板「${activeTemplate.value.name}」已保存`);
}

function removeCurrentTemplate() {
  templates.value = deleteReportTemplate(activeTemplate.value.id);
  activeTemplateId.value = templates.value[0]?.id || '';
  runPreview();
  Message.success('已删除报表模板');
}

function exportExcel() {
  if (!renderedGrid.value.length) {
    renderedGrid.value = evaluateReportGrid(activeTemplate.value, datasetRows);
  }
  exportRenderedGridToExcel(activeTemplate.value, renderedGrid.value);
  Message.success('已导出保留合并单元格与样式的 Excel (.xls)');
}

function printReport() {
  viewMode.value = 'preview';
  setTimeout(() => window.print(), 150);
}

onMounted(runPreview);
</script>

<style scoped>
.cr-top-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 18px;
  margin-bottom: 14px;
  flex-wrap: wrap;
  gap: 10px;
}
.cr-preview-paper {
  padding: 22px 26px;
}
.cr-paper-meta {
  display: flex;
  justify-content: space-between;
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  margin-bottom: 12px;
}
.cr-table-scroll {
  overflow-x: auto;
}
.cr-report-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.cr-cell {
  border: 1px solid var(--dmp-border);
  padding: 9px 12px;
  min-width: 96px;
  position: relative;
}
.cr-diagonal {
  background-image: linear-gradient(
    to top right,
    transparent calc(50% - 0.8px),
    #c9cdd4 calc(50% - 0.5px),
    #c9cdd4 calc(50% + 0.5px),
    transparent calc(50% + 0.8px)
  );
  min-width: 120px;
  height: 54px;
}
.diag-top {
  position: absolute;
  top: 6px;
  right: 10px;
  font-size: 11.5px;
}
.diag-bottom {
  position: absolute;
  bottom: 6px;
  left: 10px;
  font-size: 11.5px;
}
.alert-low {
  background: rgba(245, 63, 63, 0.12) !important;
  color: #cb2634 !important;
}
.alert-high {
  background: rgba(0, 180, 42, 0.12) !important;
  color: #009a29 !important;
}
.cr-paper-footer {
  display: flex;
  justify-content: space-between;
  margin-top: 12px;
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.cr-designer-layout {
  display: flex;
  gap: 14px;
  align-items: flex-start;
}
.cr-designer-canvas {
  flex: 1;
  min-width: 0;
  padding: 14px;
}
.cr-designer-props {
  width: 296px;
  flex-shrink: 0;
  padding: 14px;
}
.cr-format-bar {
  padding-bottom: 10px;
  margin-bottom: 10px;
  border-bottom: 1px solid var(--dmp-border);
}
.bg-dots {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.bg-dot {
  width: 16px;
  height: 16px;
  border-radius: 4px;
  border: 1px solid var(--dmp-border);
  cursor: pointer;
  padding: 0;
}
.cr-formula-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.fx-badge {
  font-style: italic;
  font-weight: 700;
  font-size: 13px;
  color: #165dff;
  padding: 2px 8px;
  border-radius: 5px;
  background: rgba(22, 93, 255, 0.1);
}
.cr-grid-wrap {
  overflow: auto;
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  user-select: none;
}
.cr-design-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
}
.cr-corner-th,
.cr-col-th,
.cr-row-th {
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text-secondary);
  font-weight: 600;
  font-size: 11.5px;
  text-align: center;
  border: 1px solid var(--dmp-border);
  padding: 5px 8px;
}
.cr-row-th {
  width: 34px;
}
.cr-design-td {
  border: 1px solid var(--dmp-border);
  padding: 7px 9px;
  min-width: 110px;
  height: 36px;
  cursor: cell;
  position: relative;
}
.cr-design-td.selected {
  background: rgba(22, 93, 255, 0.08) !important;
}
.cr-design-td.anchor {
  outline: 2px solid #165dff;
  outline-offset: -2px;
}
.design-cell-inner {
  display: flex;
  align-items: center;
  gap: 4px;
}
.cell-txt {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.exp-badge {
  font-size: 10px;
  font-weight: 700;
  padding: 0 4px;
  border-radius: 3px;
  flex-shrink: 0;
}
.exp-badge.down {
  background: rgba(22, 93, 255, 0.15);
  color: #165dff;
}
.exp-badge.right {
  background: rgba(114, 46, 209, 0.15);
  color: #722ed1;
}
.exp-badge.fx {
  background: rgba(0, 180, 42, 0.15);
  color: #00b42a;
}
.prop-sub-title {
  font-size: 12px;
  font-weight: 600;
  margin-bottom: 8px;
  color: var(--dmp-text);
}
@media print {
  .no-print {
    display: none !important;
  }
  .cr-preview-paper {
    box-shadow: none !important;
    border: none !important;
    padding: 0 !important;
  }
}
</style>
