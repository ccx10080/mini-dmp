<template>
  <div v-if="pivotData" class="pivot-wrap" @click="closeContextMenu">
    <div class="pivot-toolbar">
      <div class="pivot-meta-text">
        <span>{{ pivotData.rowLabel }} × {{ pivotData.colLabel }}</span>
        <a-tag v-if="pivotData.truncatedCols" size="small" color="orange" bordered style="margin-left: 8px">
          列组合过多，已截断至前 120 列（共 {{ pivotData.totalColCount }} 列）
        </a-tag>
        <a-tooltip v-else :content="`单击选中单元格，双击或右键/悬停 ⋯ 穿透明细${!readOnly ? '；点击表头直接排序或 ⚙ 调整列格式' : ''}`">
          <span class="pivot-help-dot">?</span>
        </a-tooltip>
      </div>

      <a-space size="small" wrap>
        <a-radio-group v-if="pivotData.hasMultiRowDims" v-model="rowLayout" type="button" size="small">
          <a-radio value="tree">树形折叠</a-radio>
          <a-radio value="tabular">平铺表格</a-radio>
        </a-radio-group>

        <a-popover v-if="!readOnly" trigger="click" position="br" :content-style="{ width: '356px', padding: '14px' }">
          <a-button size="small">列格式 ({{ pivotData.metrics.length }})</a-button>
          <template #content>
            <div class="batch-fmt-list">
              <div class="batch-fmt-title">按列独立控制单位、小数位与条件格式</div>
              <div v-for="m in pivotData.metrics" :key="'bf_' + m" class="batch-fmt-item">
                <div class="batch-fmt-name">
                  <span>{{ metricNameMap[m] || m }}</span>
                  <a-button size="small" type="text" @click="emit('reset-metric-format', m)">重置</a-button>
                </div>
                <div class="batch-fmt-ctrls">
                  <a-select
                    :model-value="getFmt(m).scale"
                    size="small"
                    style="width: 90px"
                    :disabled="getFmt(m).type === 'percent'"
                    @update:model-value="(v: any) => patchFmt(m, { scale: Number(v) as MetricScale })"
                  >
                    <a-option :value="1">原值</a-option>
                    <a-option :value="1000">千(K)</a-option>
                    <a-option :value="10000">万</a-option>
                    <a-option :value="1000000">百万</a-option>
                    <a-option :value="100000000">亿</a-option>
                  </a-select>
                  <a-select
                    :model-value="getFmt(m).decimals"
                    size="small"
                    style="width: 84px"
                    @update:model-value="(v: any) => patchFmt(m, { decimals: Number(v) })"
                  >
                    <a-option :value="0">0位小数</a-option>
                    <a-option :value="1">1位小数</a-option>
                    <a-option :value="2">2位小数</a-option>
                    <a-option :value="4">4位小数</a-option>
                  </a-select>
                  <a-select
                    :model-value="getFmt(m).condFormat || 'none'"
                    size="small"
                    style="width: 92px"
                    @update:model-value="(v: any) => patchFmt(m, { condFormat: v })"
                  >
                    <a-option value="none">无色阶</a-option>
                    <a-option value="heatmap">热力</a-option>
                    <a-option value="databar">数据条</a-option>
                    <a-option value="traffic">红绿灯</a-option>
                  </a-select>
                  <a-checkbox
                    :model-value="getFmt(m).useGrouping !== false"
                    @update:model-value="(v: any) => patchFmt(m, { useGrouping: Boolean(v) })"
                  >
                    <span style="font-size: 12px">,</span>
                  </a-checkbox>
                </div>
              </div>
            </div>
          </template>
        </a-popover>

        <a-dropdown v-if="!readOnly || allowExport !== false" trigger="click">
          <a-button size="small" type="outline">导出 ▾</a-button>
          <template #content>
            <a-doption @click="exportPivotXlsx">导出 Excel (.xlsx 含独立单位与合并表头)</a-doption>
            <a-doption @click="exportPivotCsv">导出 CSV (.csv)</a-doption>
          </template>
        </a-dropdown>
      </a-space>
    </div>

    <div class="pivot-table-scroll" :style="{ maxHeight: scrollMaxHeight }">
      <table class="pivot-table">
        <thead>
          <tr v-for="(hRow, lvlIdx) in pivotData.colHeaderRows" :key="'hr_' + lvlIdx">
            <template v-if="lvlIdx === 0">
              <template v-if="pivotData.hasMultiRowDims && rowLayout === 'tabular'">
                <th
                  v-for="(rName, rIdx) in pivotData.rowDimNames"
                  :key="'rc_' + rIdx"
                  class="pivot-corner sticky-corner th-sortable"
                  :style="{ left: `${rIdx * 124}px`, minWidth: '124px', width: '124px' }"
                  :rowspan="pivotData.headerRowCount"
                  @click="!readOnly && onHeaderSortClick(pivotData.rowDimCodes[rIdx])"
                >
                  <span class="th-sort-wrap">
                    <span>{{ rName }}</span>
                    <span
                      v-if="!readOnly && pivotData.rowDimCodes[rIdx]"
                      class="th-sort-icon"
                      :class="{ active: orderBy === pivotData.rowDimCodes[rIdx] }"
                    >
                      {{ orderBy === pivotData.rowDimCodes[rIdx] ? (orderDir === 'ASC' ? '↑' : '↓') : '⇅' }}
                    </span>
                  </span>
                </th>
              </template>
              <th
                v-else
                class="pivot-corner sticky-corner th-sortable"
                :style="{ left: '0px', minWidth: '168px' }"
                :rowspan="pivotData.headerRowCount"
                @click="!readOnly && onHeaderSortClick(pivotData.metrics.length === 1 ? pivotData.metrics[0] : pivotData.rowDimCodes[0])"
              >
                <span class="th-sort-wrap">
                  <span>
                    {{ pivotData.rowLabel }} \ {{ pivotData.colLabel }}
                    <span v-if="pivotData.metrics.length === 1" class="single-metric-unit-tag">
                      · {{ headerLabel(pivotData.metrics[0]) }}
                    </span>
                  </span>
                  <span
                    v-if="!readOnly"
                    class="th-sort-icon"
                    :class="{ active: orderBy === (pivotData.metrics.length === 1 ? pivotData.metrics[0] : pivotData.rowDimCodes[0]) }"
                  >
                    {{ orderBy === (pivotData.metrics.length === 1 ? pivotData.metrics[0] : pivotData.rowDimCodes[0]) ? (orderDir === 'ASC' ? '↑' : '↓') : '⇅' }}
                  </span>
                </span>
              </th>
            </template>
            <th
              v-for="(cell, cIdx) in hRow"
              :key="`hc_${lvlIdx}_${cIdx}`"
              :colspan="cell.span"
              class="pivot-col-th"
            >
              {{ cell.label }}
            </th>
            <th
              v-if="lvlIdx === 0"
              class="pivot-total-col"
              :colspan="pivotData.metrics.length"
              :rowspan="pivotData.colHeaderRows.length"
              style="text-align: center"
            >
              行汇总
            </th>
          </tr>
          <tr v-if="pivotData.metrics.length > 1">
            <template v-for="col in pivotData.colKeys" :key="'sub_' + col">
              <th
                v-for="m in pivotData.metrics"
                :key="col + '_' + m"
                class="pivot-sub-th th-sortable"
                @click="!readOnly && onHeaderSortClick(m)"
              >
                <span class="sub-th-inner">
                  <span>{{ headerLabel(m) }}</span>
                  <span v-if="!readOnly" class="th-sort-icon" :class="{ active: orderBy === m }" title="点击按此指标排序">
                    {{ orderBy === m ? (orderDir === 'ASC' ? '↑' : '↓') : '⇅' }}
                  </span>
                  <a-popover v-if="!readOnly" trigger="click" position="bottom" :content-style="{ width: '272px', padding: '12px' }">
                    <button type="button" class="th-gear-btn" title="独立设置该列单位与格式" @click.stop>⚙</button>
                    <template #content>
                      <div class="col-fmt-pop">
                        <div class="col-fmt-head">
                          <span>{{ metricNameMap[m] || m }}</span>
                          <a-button size="small" type="text" @click="emit('reset-metric-format', m)">恢复默认</a-button>
                        </div>
                        <div class="col-fmt-row">
                          <span>类型</span>
                          <a-select
                            :model-value="getFmt(m).type"
                            size="small"
                            style="width: 150px"
                            @update:model-value="(v: any) => patchFmt(m, { type: v })"
                          >
                            <a-option value="auto">自动</a-option>
                            <a-option value="number">纯数字</a-option>
                            <a-option value="currency">货币 (¥)</a-option>
                            <a-option value="percent">百分比 (%)</a-option>
                          </a-select>
                        </div>
                        <div class="col-fmt-row">
                          <span>单位</span>
                          <a-select
                            :model-value="getFmt(m).scale"
                            size="small"
                            style="width: 150px"
                            :disabled="getFmt(m).type === 'percent'"
                            @update:model-value="(v: any) => patchFmt(m, { scale: Number(v) as MetricScale })"
                          >
                            <a-option :value="1">原值 (×1)</a-option>
                            <a-option :value="1000">千 (K)</a-option>
                            <a-option :value="10000">万 (10⁴)</a-option>
                            <a-option :value="1000000">百万 (M)</a-option>
                            <a-option :value="100000000">亿 (10⁸)</a-option>
                          </a-select>
                        </div>
                        <div class="col-fmt-row">
                          <span>小数</span>
                          <a-radio-group
                            :model-value="getFmt(m).decimals"
                            type="button"
                            size="small"
                            @update:model-value="(v: any) => patchFmt(m, { decimals: Number(v) })"
                          >
                            <a-radio :value="0">0</a-radio>
                            <a-radio :value="1">1</a-radio>
                            <a-radio :value="2">2</a-radio>
                            <a-radio :value="4">4</a-radio>
                          </a-radio-group>
                        </div>
                        <div class="col-fmt-row">
                          <span>条件</span>
                          <a-select
                            :model-value="getFmt(m).condFormat || 'none'"
                            size="small"
                            style="width: 150px"
                            @update:model-value="(v: any) => patchFmt(m, { condFormat: v })"
                          >
                            <a-option value="none">无</a-option>
                            <a-option value="heatmap">热力色阶</a-option>
                            <a-option value="databar">数据条</a-option>
                            <a-option value="traffic">红绿灯</a-option>
                          </a-select>
                        </div>
                        <div class="col-fmt-row">
                          <a-checkbox
                            :model-value="getFmt(m).useGrouping !== false"
                            @update:model-value="(v: any) => patchFmt(m, { useGrouping: Boolean(v) })"
                          >
                            <span style="font-size: 12px">千分位</span>
                          </a-checkbox>
                          <a-checkbox
                            :model-value="Boolean(getFmt(m).showPct)"
                            @update:model-value="(v: any) => patchFmt(m, { showPct: Boolean(v) })"
                          >
                            <span style="font-size: 12px">占比 %</span>
                          </a-checkbox>
                        </div>
                      </div>
                    </template>
                  </a-popover>
                </span>
              </th>
            </template>
            <th
              v-for="m in pivotData.metrics"
              :key="'tot_' + m"
              class="pivot-sub-th pivot-total-col th-sortable"
              @click="!readOnly && onHeaderSortClick(m)"
            >
              <span class="sub-th-inner">
                <span>{{ headerLabel(m) }}</span>
                <span v-if="!readOnly" class="th-sort-icon" :class="{ active: orderBy === m }">
                  {{ orderBy === m ? (orderDir === 'ASC' ? '↑' : '↓') : '⇅' }}
                </span>
              </span>
            </th>
          </tr>
        </thead>

        <!-- 平铺表格布局（多级行维度合并单元格） -->
        <tbody v-if="pivotData.hasMultiRowDims && rowLayout === 'tabular'">
          <tr v-for="rowItem in pivotData.tabularRows" :key="'tab_' + rowItem.rk">
            <template v-for="(val, dimIdx) in rowItem.tuple" :key="'tdim_' + dimIdx">
              <td
                v-if="dimIdx > 0 || rowItem.firstColSpan > 0"
                :rowspan="dimIdx === 0 ? rowItem.firstColSpan : 1"
                class="pivot-row-head sticky-left"
                :style="{ left: `${dimIdx * 124}px`, minWidth: '124px', width: '124px' }"
              >
                <div class="row-head-inner">
                  <span
                    :class="{ 'drill-link': !readOnly }"
                    :title="readOnly ? val : '点击按此值下钻'"
                    @click="!readOnly && emit('drill', dimIdx === 0 ? val : rowItem.rk)"
                  >
                    {{ val }}
                  </span>
                  <a-dropdown v-if="!readOnly && freeDrillDims.length" trigger="click" position="bl">
                    <span class="free-drill-trigger" title="自由下钻至指定维度" @click.stop>▾</span>
                    <template #content>
                      <a-doption
                        v-for="fd in freeDrillDims"
                        :key="fd.dim_code"
                        @click="emit('drill', dimIdx === 0 ? val : rowItem.rk, fd.dim_code)"
                      >
                        下钻至：{{ fd.dim_name || fd.dim_code }}
                      </a-doption>
                    </template>
                  </a-dropdown>
                </div>
              </td>
            </template>
            <template v-for="ck in pivotData.colKeys" :key="rowItem.rk + '_t_' + ck">
              <td
                v-for="m in pivotData.metrics"
                :key="rowItem.rk + '_t_' + ck + '_' + m"
                class="pivot-cell pivot-cell-clickable"
                :class="{ 'pivot-cell-selected': selectedCellKey === cellKey(rowItem.rk, ck, m) }"
                :style="cellBgStyle(rowItem.cells[ck]?.[m], pivotData.maxByMetric[m], m)"
                @click.stop="onCellSelect(rowItem.rk, rowItem.tuple, ck, m, rowItem.cells[ck]?.[m])"
                @dblclick.stop="onCellDoubleClick(rowItem.rk, rowItem.tuple, ck, m, rowItem.cells[ck]?.[m])"
                @contextmenu.prevent.stop="openCellMenu($event, rowItem.rk, rowItem.tuple, ck, m, rowItem.cells[ck]?.[m])"
              >
                <div class="cell-inner-wrap">
                  <div v-if="getFmt(m).condFormat === 'databar'" class="databar-wrap">
                    <div
                      class="databar-fill"
                      :style="{ width: `${calcRatioPct(rowItem.cells[ck]?.[m], pivotData.maxByMetric[m])}%` }"
                    />
                    <span class="databar-text">{{ fmt(rowItem.cells[ck]?.[m], m) }}</span>
                  </div>
                  <div v-else class="cell-val-line">
                    <span
                      v-if="getFmt(m).condFormat === 'traffic' && rowItem.cells[ck]?.[m] !== undefined"
                      class="traffic-dot"
                      :class="trafficLevel(rowItem.cells[ck]?.[m], pivotData.minByMetric[m], pivotData.maxByMetric[m])"
                    />
                    <span>{{ fmt(rowItem.cells[ck]?.[m], m) }}</span>
                  </div>
                  <button
                    type="button"
                    class="cell-more-btn"
                    title="更多操作（穿透明细 / 下钻 / 筛选 / 复制）"
                    @click.stop="openCellMenu($event, rowItem.rk, rowItem.tuple, ck, m, rowItem.cells[ck]?.[m])"
                  >⋯</button>
                </div>
                <div v-if="getFmt(m).showPct && rowItem.cells[ck]?.[m]" class="pivot-pct">
                  {{ ((rowItem.cells[ck][m] / Math.max(pivotData.grandTotals[m], 1)) * 100).toFixed(1) }}%
                </div>
              </td>
            </template>
            <td v-for="m in pivotData.metrics" :key="rowItem.rk + '_trt_' + m" class="pivot-total-cell">
              {{ fmt(rowItem.rowTotals[m], m) }}
            </td>
          </tr>
        </tbody>

        <!-- 树形折叠布局 -->
        <tbody v-else>
          <template v-for="grp in pivotData.groups" :key="grp.key">
            <tr v-if="pivotData.hasMultiRowDims" class="pivot-group-row">
              <td class="pivot-row-head sticky-left pivot-group-head" style="left: 0px" @click="toggleGroup(grp.key)">
                <span class="pivot-toggle-icon">{{ collapsedGroups[grp.key] ? '▸' : '▾' }}</span>
                <span>{{ grp.key }}</span>
                <span class="pivot-group-cnt">({{ grp.children.length }})</span>
              </td>
              <template v-for="ck in pivotData.colKeys" :key="grp.key + '_' + ck">
                <td v-for="m in pivotData.metrics" :key="grp.key + '_' + ck + '_' + m" class="pivot-group-cell">
                  {{ fmt(grp.totals[ck]?.[m], m) }}
                </td>
              </template>
              <td v-for="m in pivotData.metrics" :key="grp.key + '_rt_' + m" class="pivot-total-cell">
                {{ fmt(grp.rowTotals[m], m) }}
              </td>
            </tr>

            <template v-if="!pivotData.hasMultiRowDims || !collapsedGroups[grp.key]">
              <tr v-for="rowItem in grp.children" :key="rowItem.rk">
                <td
                  class="pivot-row-head sticky-left"
                  :style="{ left: '0px', paddingLeft: pivotData.hasMultiRowDims ? '24px' : '12px' }"
                >
                  <div class="row-head-inner">
                    <span
                      :class="{ 'drill-link': !readOnly }"
                      :title="readOnly ? rowItem.rk : '点击按此值下钻'"
                      @click="!readOnly && emit('drill', rowItem.rk)"
                    >
                      {{ pivotData.hasMultiRowDims ? rowItem.subLabel : rowItem.rk }}
                    </span>
                    <a-dropdown v-if="!readOnly && freeDrillDims.length" trigger="click" position="bl">
                      <span class="free-drill-trigger" title="自由下钻至指定维度" @click.stop>▾</span>
                      <template #content>
                        <a-doption
                          v-for="fd in freeDrillDims"
                          :key="fd.dim_code"
                          @click="emit('drill', rowItem.rk, fd.dim_code)"
                        >
                          下钻至：{{ fd.dim_name || fd.dim_code }}
                        </a-doption>
                      </template>
                    </a-dropdown>
                  </div>
                </td>
                <template v-for="ck in pivotData.colKeys" :key="rowItem.rk + '_' + ck">
                  <td
                    v-for="m in pivotData.metrics"
                    :key="rowItem.rk + '_' + ck + '_' + m"
                    class="pivot-cell pivot-cell-clickable"
                    :class="{ 'pivot-cell-selected': selectedCellKey === cellKey(rowItem.rk, ck, m) }"
                    :style="cellBgStyle(rowItem.cells[ck]?.[m], pivotData.maxByMetric[m], m)"
                    @click.stop="onCellSelect(rowItem.rk, rowItem.tuple, ck, m, rowItem.cells[ck]?.[m])"
                    @dblclick.stop="onCellDoubleClick(rowItem.rk, rowItem.tuple, ck, m, rowItem.cells[ck]?.[m])"
                    @contextmenu.prevent.stop="openCellMenu($event, rowItem.rk, rowItem.tuple, ck, m, rowItem.cells[ck]?.[m])"
                  >
                    <div class="cell-inner-wrap">
                      <div v-if="getFmt(m).condFormat === 'databar'" class="databar-wrap">
                        <div
                          class="databar-fill"
                          :style="{ width: `${calcRatioPct(rowItem.cells[ck]?.[m], pivotData.maxByMetric[m])}%` }"
                        />
                        <span class="databar-text">{{ fmt(rowItem.cells[ck]?.[m], m) }}</span>
                      </div>
                      <div v-else class="cell-val-line">
                        <span
                          v-if="getFmt(m).condFormat === 'traffic' && rowItem.cells[ck]?.[m] !== undefined"
                          class="traffic-dot"
                          :class="trafficLevel(rowItem.cells[ck]?.[m], pivotData.minByMetric[m], pivotData.maxByMetric[m])"
                        />
                        <span>{{ fmt(rowItem.cells[ck]?.[m], m) }}</span>
                      </div>
                      <button
                        type="button"
                        class="cell-more-btn"
                        title="更多操作（穿透明细 / 下钻 / 筛选 / 复制）"
                        @click.stop="openCellMenu($event, rowItem.rk, rowItem.tuple, ck, m, rowItem.cells[ck]?.[m])"
                      >⋯</button>
                    </div>
                    <div v-if="getFmt(m).showPct && rowItem.cells[ck]?.[m]" class="pivot-pct">
                      {{ ((rowItem.cells[ck][m] / Math.max(pivotData.grandTotals[m], 1)) * 100).toFixed(1) }}%
                    </div>
                  </td>
                </template>
                <td v-for="m in pivotData.metrics" :key="rowItem.rk + '_rt_' + m" class="pivot-total-cell">
                  {{ fmt(rowItem.rowTotals[m], m) }}
                </td>
              </tr>
            </template>
          </template>
        </tbody>

        <tfoot>
          <tr>
            <td
              class="pivot-row-head sticky-left sticky-foot-corner"
              style="left: 0px"
              :colspan="pivotData.hasMultiRowDims && rowLayout === 'tabular' ? pivotData.rowDimNames.length : 1"
            >
              列汇总
            </td>
            <template v-for="ck in pivotData.colKeys" :key="'ft_' + ck">
              <td v-for="m in pivotData.metrics" :key="'ft_' + ck + '_' + m" class="pivot-total-cell">
                {{ fmt(pivotData.colTotals[ck]?.[m], m) }}
              </td>
            </template>
            <td v-for="m in pivotData.metrics" :key="'gt_' + m" class="pivot-grand-total">
              {{ fmt(pivotData.grandTotals[m], m) }}
            </td>
          </tr>
        </tfoot>
      </table>
    </div>

    <!-- 单元格上下文菜单（右键或悬停 ⋯ 触发，无遮挡） -->
    <Teleport to="body">
      <div
        v-if="ctxMenu.visible"
        class="cell-ctx-menu"
        :style="{ left: `${ctxMenu.x}px`, top: `${ctxMenu.y}px` }"
        @click.stop
      >
        <div
          v-if="allowDrillthrough !== false"
          class="ctx-menu-item primary"
          @click="runContextAction('drillthrough')"
        >
          <span>🔍 查看底层明细（底部分屏）</span>
        </div>
        <div v-if="!readOnly" class="ctx-menu-item" @click="runContextAction('drill')">
          <span>⬇ 向下钻取</span>
        </div>
        <div v-if="!readOnly" class="ctx-menu-item" @click="runContextAction('include')">
          <span>🎯 仅看此项（加入筛选）</span>
        </div>
        <div v-if="!readOnly" class="ctx-menu-item" @click="runContextAction('exclude')">
          <span>🚫 排除此项</span>
        </div>
        <div class="ctx-menu-divider" />
        <div class="ctx-menu-item" @click="runContextAction('copy')">
          <span>📋 复制当前数值</span>
        </div>
      </div>
    </Teleport>
  </div>
  <a-empty
    v-else
    description="请至少选择 1 个行维度和 1 个透视列维度（或 2 个以上维度）以生成二维交叉透视表"
  />
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import * as XLSX from 'xlsx';
import {
  DEFAULT_METRIC_FORMAT,
  formatMetricHeaderLabel,
  formatMetricValue,
  type MetricFormatConfig,
  type MetricScale,
  type PivotDataModel,
} from './olapTypes';

export interface CellDrillthroughPayload {
  rowDimCodes: string[];
  rowValues: string[];
  colDimCodes: string[];
  colValues: string[];
  metric: string;
  value: number | undefined;
}

export type CellContextActionType = 'drillthrough' | 'drill' | 'include' | 'exclude' | 'copy';

const props = withDefaults(
  defineProps<{
    pivotData: PivotDataModel | null;
    modelCode: string;
    metricNameMap: Record<string, string>;
    metricUnitMap: Record<string, string>;
    metricFormats: Record<string, MetricFormatConfig>;
    freeDrillDims: Array<{ dim_code: string; dim_name?: string }>;
    orderBy?: string;
    orderDir?: string;
    readOnly?: boolean;
    allowExport?: boolean;
    allowDrillthrough?: boolean;
    scrollMaxHeight?: string;
  }>(),
  {
    orderBy: '',
    orderDir: 'DESC',
    readOnly: false,
    allowExport: true,
    allowDrillthrough: true,
    scrollMaxHeight: '520px',
  }
);

const emit = defineEmits<{
  (e: 'drill', rawVal: string, targetDim?: string): void;
  (e: 'cell-select', payload: CellDrillthroughPayload): void;
  (e: 'cell-drillthrough', payload: CellDrillthroughPayload): void;
  (e: 'cell-context-action', action: CellContextActionType, payload: CellDrillthroughPayload): void;
  (e: 'update-metric-format', code: string, patch: Partial<MetricFormatConfig>): void;
  (e: 'reset-metric-format', code: string): void;
  (e: 'sort-change', field: string, dir: 'ASC' | 'DESC' | ''): void;
}>();

function onHeaderSortClick(field?: string) {
  if (!field) return;
  if (props.orderBy !== field) {
    emit('sort-change', field, 'DESC');
  } else if (props.orderDir === 'DESC') {
    emit('sort-change', field, 'ASC');
  } else {
    emit('sort-change', '', '');
  }
}

const rowLayout = ref<'tree' | 'tabular'>('tree');
const collapsedGroups = reactive<Record<string, boolean>>({});
const selectedCellKey = ref('');

const ctxMenu = reactive<{
  visible: boolean;
  x: number;
  y: number;
  payload: CellDrillthroughPayload | null;
}>({
  visible: false,
  x: 0,
  y: 0,
  payload: null,
});

function closeContextMenu() {
  ctxMenu.visible = false;
}

onMounted(() => window.addEventListener('click', closeContextMenu));
onBeforeUnmount(() => window.removeEventListener('click', closeContextMenu));

function cellKey(rk: string, ck: string, m: string): string {
  return `${rk}\u0001${ck}\u0001${m}`;
}

function buildCellPayload(rowTuple: string[], colKey: string, metric: string, value: number | undefined): CellDrillthroughPayload {
  return {
    rowDimCodes: props.pivotData?.rowDimCodes || [],
    rowValues: rowTuple,
    colDimCodes: props.pivotData?.colDimCodes || [],
    colValues: colKey.split(' / '),
    metric,
    value,
  };
}

function onCellSelect(rk: string, rowTuple: string[], colKey: string, metric: string, value: number | undefined) {
  closeContextMenu();
  selectedCellKey.value = cellKey(rk, colKey, metric);
  emit('cell-select', buildCellPayload(rowTuple, colKey, metric, value));
}

function onCellDoubleClick(rk: string, rowTuple: string[], colKey: string, metric: string, value: number | undefined) {
  closeContextMenu();
  selectedCellKey.value = cellKey(rk, colKey, metric);
  if (props.allowDrillthrough === false) return;
  emit('cell-drillthrough', buildCellPayload(rowTuple, colKey, metric, value));
}

function openCellMenu(
  ev: MouseEvent,
  rk: string,
  rowTuple: string[],
  colKey: string,
  metric: string,
  value: number | undefined
) {
  selectedCellKey.value = cellKey(rk, colKey, metric);
  const payload = buildCellPayload(rowTuple, colKey, metric, value);
  const menuW = 216;
  const menuH = 190;
  ctxMenu.x = Math.min(ev.clientX, window.innerWidth - menuW - 12);
  ctxMenu.y = Math.min(ev.clientY, window.innerHeight - menuH - 12);
  ctxMenu.payload = payload;
  ctxMenu.visible = true;
}

async function runContextAction(action: CellContextActionType) {
  const payload = ctxMenu.payload;
  closeContextMenu();
  if (!payload) return;
  if (action === 'copy') {
    const text = fmt(payload.value, payload.metric);
    try {
      await navigator.clipboard.writeText(text);
      Message.success(`已复制：${text}`);
    } catch {
      Message.info(text);
    }
    return;
  }
  if (action === 'drillthrough') {
    emit('cell-drillthrough', payload);
    return;
  }
  emit('cell-context-action', action, payload);
}

function toggleGroup(groupKey: string) {
  collapsedGroups[groupKey] = !collapsedGroups[groupKey];
}

function getFmt(metricCode: string): MetricFormatConfig {
  return props.metricFormats[metricCode] || DEFAULT_METRIC_FORMAT;
}

function patchFmt(metricCode: string, patch: Partial<MetricFormatConfig>) {
  emit('update-metric-format', metricCode, patch);
}

function headerLabel(metricCode: string): string {
  const base = props.metricNameMap[metricCode] || metricCode;
  return formatMetricHeaderLabel(base, props.metricFormats[metricCode], props.metricUnitMap[metricCode]);
}

function fmt(v: any, metricCode: string): string {
  return formatMetricValue(v, getFmt(metricCode));
}

function calcRatioPct(val: number | undefined, maxCell: number): number {
  if (!val || val <= 0) return 0;
  return Math.max(4, Math.min(100, Math.round((val / Math.max(maxCell, 1)) * 100)));
}

function cellBgStyle(val: number | undefined, maxCell: number, metricCode: string) {
  if (getFmt(metricCode).condFormat !== 'heatmap' || !val || val <= 0) return {};
  const ratio = Math.min(1, val / Math.max(maxCell, 1));
  return { background: `rgba(22, 93, 255, ${(0.06 + ratio * 0.28).toFixed(2)})` };
}

function trafficLevel(val: number | undefined, minCell: number, maxCell: number): string {
  if (val === undefined || val === null) return 'mid';
  const span = Math.max(maxCell - minCell, 1);
  const ratio = (val - minCell) / span;
  if (ratio >= 0.66) return 'high';
  if (ratio <= 0.33) return 'low';
  return 'mid';
}

function scaledExportNum(val: number | undefined, metricCode: string): number {
  const n = Number(val ?? 0);
  const cfg = getFmt(metricCode);
  const scale = cfg.scale || 1;
  const scaled = scale > 1 ? n / scale : n;
  const d = cfg.decimals ?? 2;
  const factor = Math.pow(10, d);
  return Math.round(scaled * factor) / factor;
}

function exportPivotXlsx() {
  const pd = props.pivotData;
  if (!pd) return;
  const aoa: any[][] = [];
  const merges: XLSX.Range[] = [];
  const isTabular = pd.hasMultiRowDims && rowLayout.value === 'tabular';
  const leftCols = isTabular ? pd.rowDimNames.length : 1;
  const totalMetricCols = pd.colKeys.length * pd.metrics.length;

  pd.colHeaderRows.forEach((hRow, lvlIdx) => {
    const rowArr: any[] = [];
    if (lvlIdx === 0) {
      if (isTabular) {
        pd.rowDimNames.forEach((rName, rIdx) => {
          rowArr.push(rName);
          if (pd.headerRowCount > 1) {
            merges.push({ s: { r: 0, c: rIdx }, e: { r: pd.headerRowCount - 1, c: rIdx } });
          }
        });
      } else {
        const cornerText =
          pd.metrics.length === 1
            ? `${pd.rowLabel} \\ ${pd.colLabel} (${headerLabel(pd.metrics[0])})`
            : `${pd.rowLabel} \\ ${pd.colLabel}`;
        rowArr.push(cornerText);
        if (pd.headerRowCount > 1) {
          merges.push({ s: { r: 0, c: 0 }, e: { r: pd.headerRowCount - 1, c: 0 } });
        }
      }
    } else {
      for (let i = 0; i < leftCols; i++) rowArr.push('');
    }

    let cCursor = leftCols;
    for (const cell of hRow) {
      rowArr.push(cell.label);
      if (cell.span > 1) {
        merges.push({ s: { r: lvlIdx, c: cCursor }, e: { r: lvlIdx, c: cCursor + cell.span - 1 } });
        for (let k = 1; k < cell.span; k++) rowArr.push('');
      }
      cCursor += cell.span;
    }

    if (lvlIdx === 0) {
      rowArr.push('行汇总');
      if (pd.metrics.length > 1 || pd.colHeaderRows.length > 1) {
        merges.push({
          s: { r: 0, c: leftCols + totalMetricCols },
          e: { r: pd.colHeaderRows.length - 1, c: leftCols + totalMetricCols + pd.metrics.length - 1 },
        });
      }
      for (let k = 1; k < pd.metrics.length; k++) rowArr.push('');
    } else {
      for (let k = 0; k < pd.metrics.length; k++) rowArr.push('');
    }
    aoa.push(rowArr);
  });

  if (pd.metrics.length > 1) {
    const subRow: any[] = Array(leftCols).fill('');
    for (let i = 0; i < pd.colKeys.length; i++) {
      for (const m of pd.metrics) subRow.push(headerLabel(m));
    }
    for (const m of pd.metrics) subRow.push(headerLabel(m));
    aoa.push(subRow);
  }

  if (isTabular) {
    pd.tabularRows.forEach((rowItem) => {
      const rIdx = aoa.length;
      const arr: any[] = [...rowItem.tuple];
      if (rowItem.firstColSpan > 1) {
        merges.push({ s: { r: rIdx, c: 0 }, e: { r: rIdx + rowItem.firstColSpan - 1, c: 0 } });
      }
      for (const ck of pd.colKeys) {
        for (const m of pd.metrics) arr.push(scaledExportNum(rowItem.cells[ck]?.[m], m));
      }
      for (const m of pd.metrics) arr.push(scaledExportNum(rowItem.rowTotals[m], m));
      aoa.push(arr);
    });
  } else {
    for (const grp of pd.groups) {
      for (const child of grp.children) {
        const arr: any[] = [child.rk];
        for (const ck of pd.colKeys) {
          for (const m of pd.metrics) arr.push(scaledExportNum(child.cells[ck]?.[m], m));
        }
        for (const m of pd.metrics) arr.push(scaledExportNum(child.rowTotals[m], m));
        aoa.push(arr);
      }
    }
  }

  const footRowIdx = aoa.length;
  const footArr: any[] = ['列汇总', ...Array(Math.max(0, leftCols - 1)).fill('')];
  if (leftCols > 1) {
    merges.push({ s: { r: footRowIdx, c: 0 }, e: { r: footRowIdx, c: leftCols - 1 } });
  }
  for (const ck of pd.colKeys) {
    for (const m of pd.metrics) footArr.push(scaledExportNum(pd.colTotals[ck]?.[m], m));
  }
  for (const m of pd.metrics) footArr.push(scaledExportNum(pd.grandTotals[m], m));
  aoa.push(footArr);

  const ws = XLSX.utils.aoa_to_sheet(aoa);
  ws['!merges'] = merges;
  ws['!cols'] = Array(leftCols + totalMetricCols + pd.metrics.length).fill({ wch: 16 });
  const wb = XLSX.utils.book_new();
  XLSX.utils.book_append_sheet(wb, ws, '交叉透视表');
  XLSX.writeFile(wb, `${props.modelCode}_pivot.xlsx`);
  Message.success('已导出带独立列单位与合并表头的 Excel (.xlsx)');
}

function exportPivotCsv() {
  const pd = props.pivotData;
  if (!pd) return;
  const esc = (v: any) => `"${String(v ?? '').replace(/"/g, '""')}"`;
  const colHeaders: string[] = [];
  for (const ck of pd.colKeys) {
    for (const m of pd.metrics) {
      colHeaders.push(esc(pd.metrics.length > 1 ? `${ck} · ${headerLabel(m)}` : `${ck} (${headerLabel(m)})`));
    }
  }
  for (const m of pd.metrics) {
    colHeaders.push(esc(pd.metrics.length > 1 ? `行汇总 · ${headerLabel(m)}` : '行汇总'));
  }
  const header = [esc(`${pd.rowLabel} \\ ${pd.colLabel}`), ...colHeaders].join(',');
  const body: string[] = [];
  for (const grp of pd.groups) {
    for (const child of grp.children) {
      const cells: string[] = [];
      for (const ck of pd.colKeys) {
        for (const m of pd.metrics) cells.push(esc(scaledExportNum(child.cells[ck]?.[m], m)));
      }
      for (const m of pd.metrics) cells.push(esc(scaledExportNum(child.rowTotals[m], m)));
      body.push([esc(child.rk), ...cells].join(','));
    }
  }
  const footerCells: string[] = [];
  for (const ck of pd.colKeys) {
    for (const m of pd.metrics) footerCells.push(esc(scaledExportNum(pd.colTotals[ck]?.[m], m)));
  }
  for (const m of pd.metrics) footerCells.push(esc(scaledExportNum(pd.grandTotals[m], m)));
  const footer = [esc('列汇总'), ...footerCells].join(',');

  const csv = '\uFEFF' + [header, ...body, footer].join('\n');
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `${props.modelCode}_pivot_multi.csv`;
  a.click();
  URL.revokeObjectURL(url);
  Message.success('已导出 CSV 交叉透视表');
}
</script>

<style scoped>
.pivot-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
  flex-wrap: wrap;
  gap: 8px;
}
.pivot-meta-text {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--dmp-text-secondary);
}
.pivot-help-dot {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 17px;
  height: 17px;
  border-radius: 50%;
  border: 1px solid var(--dmp-border);
  font-size: 11px;
  color: var(--dmp-text-secondary);
  cursor: help;
}
.th-sortable {
  cursor: pointer;
  user-select: none;
  transition: background 0.12s ease;
}
.th-sortable:hover {
  background: rgba(37, 99, 235, 0.06) !important;
}
.th-sort-wrap {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.th-sort-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  border-radius: 4px;
  font-size: 11.5px;
  font-weight: 700;
  color: var(--dmp-text-secondary);
  opacity: 0.45;
}
.th-sortable:hover .th-sort-icon {
  opacity: 0.9;
}
.th-sort-icon.active {
  opacity: 1;
  background: #2563eb;
  color: #ffffff;
}
.pivot-table-scroll {
  overflow: auto;
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  position: relative;
}
.pivot-table {
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  font-size: 12.5px;
  font-variant-numeric: tabular-nums;
}
.pivot-table th,
.pivot-table td {
  padding: 7px 10px;
  border-bottom: 1px solid var(--dmp-border);
  border-right: 1px solid var(--dmp-border);
  text-align: right;
  white-space: nowrap;
  background-clip: padding-box;
}
.pivot-table thead {
  position: sticky;
  top: 0;
  z-index: 4;
}
.pivot-table thead th {
  background: var(--dmp-surface-subtle, #f7f8fa);
  font-weight: 600;
  color: var(--dmp-text);
}
.pivot-col-th {
  text-align: center !important;
}
.pivot-corner,
.pivot-row-head {
  text-align: left !important;
  font-weight: 600;
  background: var(--dmp-surface-subtle, #f7f8fa);
}
.single-metric-unit-tag {
  font-weight: 500;
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.sticky-corner {
  position: sticky;
  z-index: 6 !important;
  box-shadow: 2px 0 6px -2px rgba(0, 0, 0, 0.08);
}
.sticky-left {
  position: sticky;
  z-index: 2;
  background: var(--dmp-surface-subtle, #f7f8fa) !important;
  box-shadow: 2px 0 6px -2px rgba(0, 0, 0, 0.07);
}
.pivot-table tfoot {
  position: sticky;
  bottom: 0;
  z-index: 3;
}
.pivot-table tfoot td {
  border-top: 1.5px solid var(--dmp-border);
  background: var(--dmp-surface, #ffffff);
}
.sticky-foot-corner {
  z-index: 5 !important;
}
.row-head-inner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}
.drill-link {
  cursor: pointer;
  color: #165dff;
}
.drill-link:hover {
  text-decoration: underline;
}
.free-drill-trigger {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  cursor: pointer;
  padding: 0 3px;
  border-radius: 3px;
  opacity: 0.55;
}
.free-drill-trigger:hover {
  opacity: 1;
  background: rgba(22, 93, 255, 0.1);
  color: #165dff;
}
.pivot-pct {
  font-size: 10.5px;
  color: var(--dmp-text-secondary);
}
.pivot-sub-th {
  font-size: 11.5px;
  font-weight: 500;
  color: var(--dmp-text-secondary);
}
.sub-th-inner {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.th-gear-btn {
  border: none;
  background: transparent;
  color: var(--dmp-text-secondary);
  cursor: pointer;
  font-size: 11px;
  padding: 0 2px;
  opacity: 0.45;
  line-height: 1;
}
.pivot-sub-th:hover .th-gear-btn {
  opacity: 1;
  color: #165dff;
}
.col-fmt-pop {
  display: flex;
  flex-direction: column;
  gap: 7px;
}
.col-fmt-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 600;
  padding-bottom: 5px;
  border-bottom: 1px solid var(--dmp-border);
}
.col-fmt-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.batch-fmt-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.batch-fmt-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text);
  padding-bottom: 6px;
  border-bottom: 1px solid var(--dmp-border);
}
.batch-fmt-item {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.batch-fmt-name {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 600;
}
.batch-fmt-ctrls {
  display: flex;
  align-items: center;
  gap: 6px;
}
.pivot-group-row {
  background: rgba(22, 93, 255, 0.03);
}
.pivot-group-head {
  cursor: pointer;
  color: #165dff;
}
.pivot-toggle-icon {
  display: inline-block;
  width: 14px;
}
.pivot-group-cnt {
  margin-left: 4px;
  font-size: 11px;
  font-weight: 400;
  color: var(--dmp-text-secondary);
}
.pivot-group-cell {
  font-weight: 600;
  background: rgba(22, 93, 255, 0.03);
}
.pivot-total-col,
.pivot-total-cell {
  font-weight: 600;
  background: rgba(22, 93, 255, 0.04);
}
.pivot-grand-total {
  font-weight: 700;
  color: #165dff;
  background: rgba(22, 93, 255, 0.09) !important;
}
.cell-inner-wrap {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
  position: relative;
}
.cell-more-btn {
  border: none;
  background: rgba(22, 93, 255, 0.1);
  color: #165dff;
  font-size: 11px;
  font-weight: 700;
  border-radius: 4px;
  padding: 0 4px;
  line-height: 16px;
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.12s ease;
}
.pivot-cell-clickable:hover .cell-more-btn,
.pivot-cell-selected .cell-more-btn {
  opacity: 1;
}
.cell-val-line {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 5px;
}
.databar-wrap {
  position: relative;
  min-width: 72px;
  padding: 1px 4px;
  flex: 1;
}
.databar-fill {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  border-radius: 3px;
  background: rgba(22, 93, 255, 0.16);
  pointer-events: none;
}
.databar-text {
  position: relative;
  z-index: 1;
}
.traffic-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  display: inline-block;
  flex-shrink: 0;
}
.traffic-dot.high {
  background: #00b42a;
}
.traffic-dot.mid {
  background: #ff7d00;
}
.traffic-dot.low {
  background: #f53f3f;
}
.pivot-cell-clickable {
  cursor: pointer;
  transition: box-shadow 0.12s ease;
}
.pivot-cell-clickable:hover {
  box-shadow: inset 0 0 0 1px rgba(22, 93, 255, 0.45);
}
.pivot-cell-selected {
  box-shadow: inset 0 0 0 2px #165dff !important;
}
.cell-ctx-menu {
  position: fixed;
  z-index: 9999;
  width: 212px;
  padding: 5px;
  border-radius: 8px;
  background: var(--dmp-surface, #ffffff);
  border: 1px solid var(--dmp-border, #e5e6eb);
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.16);
  font-size: 12.5px;
}
.ctx-menu-item {
  padding: 7px 10px;
  border-radius: 6px;
  cursor: pointer;
  color: var(--dmp-text, #1d2129);
  transition: background 0.12s ease;
}
.ctx-menu-item:hover {
  background: rgba(22, 93, 255, 0.08);
  color: #165dff;
}
.ctx-menu-item.primary {
  font-weight: 600;
  color: #165dff;
}
.ctx-menu-divider {
  height: 1px;
  background: var(--dmp-border, #e5e6eb);
  margin: 4px 0;
}
</style>
