<template>
  <div class="sql-layout">
    <div class="dmp-card sql-sidebar">
      <div class="sidebar-section-label">目标数据源</div>
      <a-select v-model="sqlDsCode" size="small" style="width: 100%; margin-bottom: 10px" @change="loadSqlSchemaTables">
        <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">
          {{ ds.name }} ({{ ds.code }})
        </a-option>
      </a-select>
      <a-input-search v-model="sqlTableKeyword" size="mini" placeholder="过滤物理表..." allow-clear style="margin-bottom: 8px" />

      <div class="sql-table-tree">
        <div v-for="tb in filteredSqlTables" :key="tb" class="sql-tree-node">
          <div class="sql-tree-head" @click="toggleSqlTableExpand(tb)">
            <span class="sql-tb-name" :title="tb">{{ expandedSqlTable === tb ? '▾' : '▸' }} {{ tb }}</span>
            <button type="button" class="mini-chip-btn" title="插入表名" @click.stop="insertSqlToken(tb)">插</button>
          </div>
          <div v-if="expandedSqlTable === tb" class="sql-tree-cols">
            <div v-for="c in (sqlTableColsMap[tb] || [])" :key="c.name" class="sql-col-item" @click="insertSqlToken(c.name)">
              <span>{{ c.name }}</span>
              <span class="sql-col-type">{{ c.type }}</span>
            </div>
          </div>
        </div>
        <a-empty v-if="!filteredSqlTables.length" description="暂无物理表" />
      </div>
    </div>

    <div class="sql-main">
      <div class="dmp-card" style="padding: 14px 16px">
        <div style="display: flex; align-items: center; justify-content: space-between; margin-bottom: 10px; flex-wrap: wrap; gap: 8px">
          <span style="font-size: 12.5px; font-weight: 600">只读 SQL 编辑器（支持 <code>${param}</code> 动态参数模板）</span>
          <a-space size="mini" wrap>
            <a-button size="mini" @click="sqlText = `SELECT region_name, SUM(pay_amount) AS gmv, SUM(paid_order_cnt) AS orders\nFROM dws.dws_trade_order_1d\nWHERE pay_date >= DATE '\${start_date}'\nGROUP BY 1 ORDER BY gmv DESC`">
              示例：参数化模板
            </a-button>
            <a-button size="mini" @click="sqlText = 'SELECT * FROM dws.dws_trade_order_1d ORDER BY pay_date DESC LIMIT 50'">
              示例：DWS 汇总
            </a-button>
            <a-button size="mini" @click="sqlText = 'SELECT * FROM dwd.dwd_trade_order_detail'">
              示例：无 LIMIT 护栏
            </a-button>
          </a-space>
        </div>

        <div v-if="detectedSqlParams.length" class="sql-params-bar">
          <span style="font-size: 12px; font-weight: 600; color: #165dff">参数模板：</span>
          <span v-for="p in detectedSqlParams" :key="p" class="ctrl-item">
            <code style="font-size: 11.5px">${{ '{' + p + '}' }}</code>
            <a-input v-model="sqlParamValues[p]" size="mini" style="width: 120px" :placeholder="`输入 ${p}`" />
          </span>
        </div>

        <a-textarea
          v-model="sqlText"
          :auto-size="{ minRows: 5, maxRows: 10 }"
          placeholder="输入只读 SELECT / WITH / SHOW 语句，按 Cmd/Ctrl + Enter 执行..."
          style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
          @keydown="onSqlKeydown"
        />
      </div>

      <div class="dmp-card" style="padding: 14px 16px">
        <a-tabs v-model:active-key="sqlResultTab" type="rounded" size="small">
          <a-tab-pane key="result" :title="`查询结果 (${sqlRows.length})`">
            <div v-if="sqlRows.length" style="margin-bottom: 8px; display: flex; align-items: center; gap: 10px; font-size: 12px; color: var(--dmp-text-secondary)">
              <span>共返回 {{ sqlRows.length }} 条记录</span>
              <a-tag v-if="sqlAutoLimited" size="small" color="orange" bordered>
                已自动附加 LIMIT {{ sqlAppliedLimit }} 安全护栏
              </a-tag>
            </div>
            <a-table
              :data="sqlRows"
              :columns="sqlColumns"
              :pagination="{ pageSize: 20 }"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
              :scroll="{ x: 'max-content', y: 460 }"
            />
          </a-tab-pane>

          <a-tab-pane key="viz" title="透视与 ECharts 图表">
            <div v-if="sqlRows.length && sqlNumCols.length">
              <div class="pivot-toolbar">
                <a-space size="small" wrap>
                  <a-radio-group v-model="sqlVizType" type="button" size="mini">
                    <a-radio value="bar">柱状图</a-radio>
                    <a-radio value="line">折线图</a-radio>
                    <a-radio value="donut">环形占比</a-radio>
                    <a-radio value="pivot">交叉透视</a-radio>
                  </a-radio-group>
                  <a-select v-model="sqlVizDim" size="mini" style="width: 128px" placeholder="行/X轴维度">
                    <a-option v-for="c in sqlDimCols" :key="c" :value="c">维度：{{ c }}</a-option>
                  </a-select>
                  <a-select
                    v-if="sqlVizType === 'pivot'"
                    v-model="sqlVizColDims"
                    size="mini"
                    multiple
                    allow-clear
                    :max-tag-count="2"
                    style="min-width: 150px; max-width: 260px"
                    placeholder="透视列(支持多列)"
                  >
                    <a-option v-for="c in sqlDimCols.filter(x => x !== sqlVizDim)" :key="c" :value="c">列：{{ c }}</a-option>
                  </a-select>
                  <a-select v-model="sqlVizNum" size="mini" style="width: 132px" placeholder="指标列">
                    <a-option v-for="c in sqlNumCols" :key="c" :value="c">指标：{{ c }}</a-option>
                  </a-select>
                </a-space>
              </div>

              <div v-if="sqlVizType !== 'pivot'" ref="sqlChartEl" class="sql-echarts-canvas" />

              <div v-else class="pivot-table-scroll">
                <div v-if="sqlPivotData?.truncatedCols" style="padding: 6px 10px; font-size: 12px; color: #ff7d00">
                  列组合过多，已截断至前 120 列（共 {{ sqlPivotData.totalColCount }} 列）
                </div>
                <table v-if="sqlPivotData" class="pivot-table">
                  <thead>
                    <tr v-for="(hRow, lvlIdx) in sqlPivotData.colHeaderRows" :key="'shr_' + lvlIdx">
                      <th v-if="lvlIdx === 0" class="pivot-corner" :rowspan="sqlPivotData.colHeaderRows.length">
                        {{ sqlPivotData.rowDim }} \ {{ sqlPivotData.colDim || sqlPivotData.numCol }}
                      </th>
                      <th
                        v-for="(cell, cIdx) in hRow"
                        :key="`shc_${lvlIdx}_${cIdx}`"
                        :colspan="cell.span"
                        style="text-align: center"
                      >
                        {{ cell.label }}
                      </th>
                      <th v-if="lvlIdx === 0" class="pivot-total-col" :rowspan="sqlPivotData.colHeaderRows.length" style="text-align: center">
                        行汇总
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="rk in sqlPivotData.rowKeys" :key="rk">
                      <td class="pivot-row-head">{{ rk }}</td>
                      <td v-for="ck in sqlPivotData.colKeys" :key="ck" class="pivot-cell">
                        {{ formatMetricValue(sqlPivotData.matrix[rk]?.[ck]) }}
                      </td>
                      <td class="pivot-total-cell">{{ formatMetricValue(sqlPivotData.rowTotals[rk]) }}</td>
                    </tr>
                  </tbody>
                  <tfoot>
                    <tr>
                      <td class="pivot-row-head">列汇总</td>
                      <td v-for="ck in sqlPivotData.colKeys" :key="ck" class="pivot-total-cell">
                        {{ formatMetricValue(sqlPivotData.colTotals[ck]) }}
                      </td>
                      <td class="pivot-grand-total">{{ formatMetricValue(sqlPivotData.grandTotal) }}</td>
                    </tr>
                  </tfoot>
                </table>
              </div>
            </div>
            <a-empty v-else description="请先执行包含至少 1 个数值列的 SQL 查询以生成透视表或图表" />
          </a-tab-pane>

          <a-tab-pane key="history" :title="`查询历史 (${sqlHistory.length})`">
            <a-table :data="sqlHistory" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
              <template #columns>
                <a-table-column title="时间" data-index="time" :width="145" />
                <a-table-column title="数据源" data-index="dsCode" :width="135" />
                <a-table-column title="SQL 语句" data-index="sql" ellipsis tooltip />
                <a-table-column title="行数 / 耗时" :width="115">
                  <template #cell="{ record }">{{ record.rowCount }} 行 · {{ record.durationMs }}ms</template>
                </a-table-column>
                <a-table-column title="操作" :width="90">
                  <template #cell="{ record }">
                    <a-button size="mini" type="outline" @click="replayHistory(record)">重跑</a-button>
                  </template>
                </a-table-column>
              </template>
            </a-table>
          </a-tab-pane>
        </a-tabs>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import * as echarts from 'echarts/core';
import { BarChart, LineChart, PieChart } from 'echarts/charts';
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';
import { dmpApi } from '../../api/client';
import {
  buildNestedColHeaderRows,
  formatMetricValue,
  SERIES_COLORS,
  sortColTuples,
  type SqlHistoryItem,
} from './olapTypes';

echarts.use([BarChart, LineChart, PieChart, TooltipComponent, LegendComponent, GridComponent, CanvasRenderer]);

const SQL_HISTORY_KEY = 'mini-dmp-sql-history-v1';
const MAX_PIVOT_COLS = 120;

const props = defineProps<{ datasources: any[] }>();
const emit = defineEmits<{
  (e: 'state-change', payload: { loading: boolean; hasRows: boolean }): void;
}>();

const sqlDsCode = ref('ds_local_duckdb');
const sqlText = ref("SELECT region_name, SUM(pay_amount) AS gmv, SUM(paid_order_cnt) AS orders\nFROM dws.dws_trade_order_1d\nWHERE pay_date >= DATE '${start_date}'\nGROUP BY 1 ORDER BY gmv DESC");
const sqlParamValues = reactive<Record<string, string>>({ start_date: '2026-11-01' });
const sqlRows = ref<any[]>([]);
const sqlLoading = ref(false);
const sqlAutoLimited = ref(false);
const sqlAppliedLimit = ref<number | null>(null);
const sqlResultTab = ref('result');
const sqlVizType = ref<'bar' | 'line' | 'donut' | 'pivot'>('bar');
const sqlVizDim = ref('');
const sqlVizColDims = ref<string[]>([]);
const sqlVizNum = ref('');
const sqlTables = ref<string[]>([]);
const sqlTableKeyword = ref('');
const expandedSqlTable = ref('');
const sqlTableColsMap = reactive<Record<string, Array<{ name: string; type: string }>>>({});
const sqlHistory = ref<SqlHistoryItem[]>(loadSqlHistory());
const sqlChartEl = ref<HTMLDivElement | null>(null);

let sqlChartInst: echarts.ECharts | null = null;
let resizeObserver: ResizeObserver | null = null;

watch(
  () => props.datasources,
  (list) => {
    if (list.length && !list.some((d) => d.code === sqlDsCode.value)) {
      sqlDsCode.value = list[0].code;
    }
    if (list.length && !sqlTables.value.length) {
      loadSqlSchemaTables();
    }
  },
  { immediate: true }
);

watch([sqlLoading, sqlRows], () => {
  emit('state-change', { loading: sqlLoading.value, hasRows: sqlRows.value.length > 0 });
});

const sqlColumns = computed(() =>
  sqlRows.value.length ? Object.keys(sqlRows.value[0]).map((k) => ({ title: k, dataIndex: k })) : []
);

const filteredSqlTables = computed(() => {
  const kw = sqlTableKeyword.value.trim().toLowerCase();
  return kw ? sqlTables.value.filter((t) => t.toLowerCase().includes(kw)) : sqlTables.value;
});

const detectedSqlParams = computed(() => {
  const matches = sqlText.value.matchAll(/\$\{([a-zA-Z0-9_]+)\}/g);
  const set = new Set<string>();
  for (const m of matches) {
    set.add(m[1]);
    if (sqlParamValues[m[1]] === undefined) sqlParamValues[m[1]] = '';
  }
  return Array.from(set);
});

const sqlNumCols = computed(() => {
  if (!sqlRows.value.length) return [];
  const sample = sqlRows.value[0];
  return Object.keys(sample).filter((k) => typeof sample[k] === 'number');
});

const sqlDimCols = computed(() => {
  if (!sqlRows.value.length) return [];
  const sample = sqlRows.value[0];
  return Object.keys(sample).filter((k) => typeof sample[k] !== 'number');
});

watch(sqlRows, (rows) => {
  if (!rows.length) return;
  if (!sqlDimCols.value.includes(sqlVizDim.value)) sqlVizDim.value = sqlDimCols.value[0] || Object.keys(rows[0])[0] || '';
  if (!sqlNumCols.value.includes(sqlVizNum.value)) sqlVizNum.value = sqlNumCols.value[0] || '';
  sqlVizColDims.value = sqlVizColDims.value.filter((c) => sqlDimCols.value.includes(c));
});

const sqlPivotData = computed(() => {
  const rDim = sqlVizDim.value;
  const cDims = sqlVizColDims.value.filter((c) => c !== rDim);
  const nCol = sqlVizNum.value;
  if (!sqlRows.value.length || !rDim || !nCol) return null;
  const rowSet = new Set<string>();
  const colTupleMap = new Map<string, string[]>();
  const matrix: Record<string, Record<string, number>> = {};
  const rowTotals: Record<string, number> = {};
  const colTotals: Record<string, number> = {};
  let grandTotal = 0;

  for (const r of sqlRows.value) {
    const rk = String(r[rDim] ?? '空');
    const cTuple = cDims.length ? cDims.map((d) => String(r[d] ?? '空')) : [nCol];
    const ck = cTuple.join(' / ');
    rowSet.add(rk);
    if (!colTupleMap.has(ck)) colTupleMap.set(ck, cTuple);
    const val = Number(r[nCol] ?? 0);
    if (!matrix[rk]) matrix[rk] = {};
    matrix[rk][ck] = (matrix[rk][ck] || 0) + val;
    rowTotals[rk] = (rowTotals[rk] || 0) + val;
    colTotals[ck] = (colTotals[ck] || 0) + val;
    grandTotal += val;
  }

  const allTuples = sortColTuples(Array.from(colTupleMap.values()));
  const truncatedCols = allTuples.length > MAX_PIVOT_COLS;
  const colTuples = truncatedCols ? allTuples.slice(0, MAX_PIVOT_COLS) : allTuples;
  const colKeys = colTuples.map((t) => t.join(' / '));
  const colHeaderRows = buildNestedColHeaderRows(colTuples, 1);

  return {
    rowDim: rDim,
    colDim: cDims.join(' / '),
    numCol: nCol,
    rowKeys: Array.from(rowSet),
    colKeys,
    colHeaderRows,
    truncatedCols,
    totalColCount: allTuples.length,
    matrix,
    rowTotals,
    colTotals,
    grandTotal,
  };
});

function renderSqlChart() {
  if (sqlResultTab.value !== 'viz' || sqlVizType.value === 'pivot' || !sqlChartEl.value) return;
  const dimCol = sqlVizDim.value;
  const numCol = sqlVizNum.value;
  if (!sqlRows.value.length || !numCol) return;

  if (!sqlChartInst) {
    sqlChartInst = echarts.init(sqlChartEl.value);
  }
  const sliced = sqlRows.value.slice(0, 30);
  const cats = sliced.map((r, i) => (dimCol ? String(r[dimCol] ?? `#${i + 1}`) : `#${i + 1}`));
  const vals = sliced.map((r) => Number(r[numCol] || 0));

  let option: any;
  if (sqlVizType.value === 'donut') {
    option = {
      color: SERIES_COLORS,
      tooltip: { trigger: 'item' },
      legend: { type: 'scroll', orient: 'vertical', right: 12, top: 'middle' },
      series: [
        {
          name: numCol,
          type: 'pie',
          radius: ['46%', '72%'],
          center: ['38%', '50%'],
          data: cats.map((name, idx) => ({ name, value: Math.max(0, vals[idx]) })).filter((d) => d.value > 0).slice(0, 12),
        },
      ],
    };
  } else {
    option = {
      color: SERIES_COLORS,
      tooltip: { trigger: 'axis' },
      grid: { left: 60, right: 24, top: 24, bottom: 40 },
      xAxis: { type: 'category', data: cats, axisLabel: { rotate: cats.length > 8 ? 20 : 0 } },
      yAxis: { type: 'value', axisLabel: { formatter: (v: number) => formatMetricValue(v, 'compact') } },
      series: [
        {
          name: numCol,
          type: sqlVizType.value === 'line' ? 'line' : 'bar',
          smooth: true,
          areaStyle: sqlVizType.value === 'line' ? { opacity: 0.14 } : undefined,
          barMaxWidth: 34,
          data: vals,
        },
      ],
    };
  }
  sqlChartInst.clear();
  sqlChartInst.setOption(option, true);
}

watch([sqlResultTab, sqlVizType, sqlVizDim, sqlVizNum, sqlRows], async () => {
  await nextTick();
  renderSqlChart();
});

function loadSqlHistory(): SqlHistoryItem[] {
  try {
    const raw = localStorage.getItem(SQL_HISTORY_KEY);
    return raw ? JSON.parse(raw) : [];
  } catch {
    return [];
  }
}

function pushSqlHistory(item: SqlHistoryItem) {
  sqlHistory.value = [item, ...sqlHistory.value.filter((h) => h.sql !== item.sql)].slice(0, 30);
  localStorage.setItem(SQL_HISTORY_KEY, JSON.stringify(sqlHistory.value));
  dmpApi.recordSqlHistory(item).catch(() => {});
}

async function loadSqlSchemaTables() {
  if (!sqlDsCode.value) return;
  expandedSqlTable.value = '';
  try {
    const res = await dmpApi.introspectTables(sqlDsCode.value);
    sqlTables.value = res.items || [];
  } catch {
    sqlTables.value = [];
  }
}

async function toggleSqlTableExpand(tb: string) {
  if (expandedSqlTable.value === tb) {
    expandedSqlTable.value = '';
    return;
  }
  expandedSqlTable.value = tb;
  if (!sqlTableColsMap[tb]) {
    try {
      const res = await dmpApi.introspectColumns(sqlDsCode.value, tb);
      sqlTableColsMap[tb] = (res.items || [])
        .map((c: any) => ({
          name: String(c.column_name || c.COLUMN_NAME || c.columnName || ''),
          type: String(c.data_type || c.DATA_TYPE || c.dataType || ''),
        }))
        .filter((c: any) => c.name);
    } catch {
      sqlTableColsMap[tb] = [];
    }
  }
}

function insertSqlToken(token: string) {
  sqlText.value = sqlText.value ? `${sqlText.value} ${token}` : token;
}

function onSqlKeydown(e: KeyboardEvent) {
  if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') {
    e.preventDefault();
    runAdhocSql();
  }
}

function replayHistory(item: SqlHistoryItem) {
  sqlDsCode.value = item.dsCode;
  sqlText.value = item.sql;
  sqlResultTab.value = 'result';
  runAdhocSql();
}

function resolveParameterizedSql(raw: string): string {
  return raw.replace(/\$\{([a-zA-Z0-9_]+)\}/g, (_, name) => {
    const val = (sqlParamValues[name] ?? '').trim();
    return val.replace(/'/g, "''");
  });
}

async function runAdhocSql() {
  if (!sqlDsCode.value || !sqlText.value.trim()) {
    Message.warning('请选择数据源并输入 SELECT 语句');
    return;
  }
  const resolvedSql = resolveParameterizedSql(sqlText.value.trim());
  sqlLoading.value = true;
  const t0 = performance.now();
  try {
    const res: any = await dmpApi.queryDatasource(sqlDsCode.value, resolvedSql);
    sqlRows.value = res.rows || [];
    sqlAutoLimited.value = Boolean(res.autoLimited);
    sqlAppliedLimit.value = res.appliedLimit || null;
    sqlResultTab.value = 'result';
    pushSqlHistory({
      time: new Date().toLocaleTimeString(),
      dsCode: sqlDsCode.value,
      sql: resolvedSql,
      rowCount: res.rowCount || 0,
      durationMs: Math.round(performance.now() - t0),
    });
    Message.success(`查询成功，返回 ${res.rowCount} 行${res.autoLimited ? `（已自动加 LIMIT ${res.appliedLimit} 保护）` : ''}`);
  } catch (e: any) {
    Message.error(e.message || 'SQL 执行失败');
  } finally {
    sqlLoading.value = false;
  }
}

function exportSqlCsv() {
  if (!sqlRows.value.length) return;
  const cols = Object.keys(sqlRows.value[0]);
  const lines = [
    cols.join(','),
    ...sqlRows.value.map((r) => cols.map((c) => `"${String(r[c] ?? '').replace(/"/g, '""')}"`).join(',')),
  ];
  const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `${sqlDsCode.value}_sql.csv`;
  a.click();
  URL.revokeObjectURL(url);
}

onMounted(async () => {
  if (sqlChartEl.value && typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => sqlChartInst?.resize());
    resizeObserver.observe(sqlChartEl.value);
  }
  try {
    const res = await dmpApi.listSqlHistory(30);
    if (res.items?.length) {
      sqlHistory.value = res.items;
      localStorage.setItem(SQL_HISTORY_KEY, JSON.stringify(sqlHistory.value));
    }
  } catch {
    // 离线降级保留本地历史
  }
});

onBeforeUnmount(() => {
  resizeObserver?.disconnect();
  sqlChartInst?.dispose();
  sqlChartInst = null;
});

defineExpose({ runAdhocSql, exportSqlCsv, loadSqlSchemaTables });
</script>

<style scoped>
.sql-layout {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}
.sql-sidebar {
  width: 226px;
  flex-shrink: 0;
  padding: 12px;
}
.sidebar-section-label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin-bottom: 8px;
}
.sql-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.sql-table-tree {
  max-height: 520px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.sql-tree-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
  padding: 5px 7px;
  border-radius: 6px;
  background: var(--dmp-surface-subtle);
  cursor: pointer;
  font-size: 12px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.sql-tb-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.sql-tree-cols {
  padding: 4px 0 4px 14px;
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.sql-col-item {
  display: flex;
  justify-content: space-between;
  font-size: 11.5px;
  padding: 2px 6px;
  border-radius: 4px;
  cursor: pointer;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.sql-col-item:hover {
  background: rgba(22, 93, 255, 0.08);
  color: #165dff;
}
.sql-col-type {
  font-size: 10.5px;
  color: var(--dmp-text-secondary);
}
.mini-chip-btn {
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
  color: var(--dmp-text-secondary);
  font-size: 11px;
  padding: 1px 5px;
  border-radius: 4px;
  cursor: pointer;
  line-height: 1.4;
}
.sql-params-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin: 0 0 8px;
  padding: 5px 10px;
  border-radius: 6px;
  background: rgba(22, 93, 255, 0.06);
}
.ctrl-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.pivot-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  flex-wrap: wrap;
  gap: 8px;
}
.sql-echarts-canvas {
  width: 100%;
  height: 340px;
}
.pivot-table-scroll {
  overflow: auto;
  max-height: 460px;
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
}
.pivot-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
  font-variant-numeric: tabular-nums;
}
.pivot-table th,
.pivot-table td {
  padding: 8px 12px;
  border-bottom: 1px solid var(--dmp-border);
  border-right: 1px solid var(--dmp-border);
  text-align: right;
  white-space: nowrap;
}
.pivot-table thead th {
  background: var(--dmp-surface-subtle);
  font-weight: 600;
}
.pivot-corner,
.pivot-row-head {
  text-align: left !important;
  font-weight: 600;
  background: var(--dmp-surface-subtle);
}
.pivot-total-col,
.pivot-total-cell {
  font-weight: 600;
  background: rgba(22, 93, 255, 0.04);
}
.pivot-grand-total {
  font-weight: 700;
  color: #165dff;
  background: rgba(22, 93, 255, 0.09);
}
</style>
