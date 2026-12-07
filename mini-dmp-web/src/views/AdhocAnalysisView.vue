<template>
  <div class="adhoc-page">
    <!-- 精简顶部主控栏 -->
    <div class="dmp-card adhoc-top-bar">
      <a-space size="small" wrap>
        <a-radio-group v-model="mode" type="button" size="small">
          <a-radio value="olap">多维分析</a-radio>
          <a-radio value="sql">即席 SQL</a-radio>
        </a-radio-group>
        <template v-if="mode === 'olap'">
          <a-button size="small" :type="sidebarCollapsed ? 'primary' : 'secondary'" @click="sidebarCollapsed = !sidebarCollapsed">
            {{ sidebarCollapsed ? '展开字段' : '收起字段' }}
          </a-button>
          <a-button size="small" :type="shelfCollapsed ? 'primary' : 'secondary'" @click="shelfCollapsed = !shelfCollapsed">
            {{ shelfCollapsed ? '展开配置' : '收起配置' }}
          </a-button>
        </template>
      </a-space>

      <a-space v-if="mode === 'olap'" size="small" wrap>
        <span class="ctrl-item">
          <span class="ctrl-label">权限</span>
          <a-select v-model="simRole" size="small" allow-clear placeholder="管理员(全部)" style="width: 126px">
            <a-option value="regional_manager">大区经理(RLS)</a-option>
            <a-option value="guest">访客(CLS脱敏)</a-option>
          </a-select>
        </span>
        <a-select
          v-if="simRole === 'regional_manager'"
          v-model="simRegion"
          size="small"
          allow-create
          style="width: 96px"
          placeholder="大区"
        >
          <a-option value="华东区">华东区</a-option>
          <a-option value="华北区">华北区</a-option>
          <a-option value="华南区">华南区</a-option>
          <a-option value="西南区">西南区</a-option>
        </a-select>
        <a-button size="small" status="success" @click="openSaveAppModal">保存应用</a-button>
        <a-dropdown trigger="click">
          <a-button size="small">更多 ▾</a-button>
          <template #content>
            <a-doption @click="swapRowsAndCols" :disabled="!olap.rowDims.length && !olap.colDims.length">行列转置</a-doption>
            <a-doption @click="exportStreamCsv">流式导出 CSV</a-doption>
            <a-doption @click="shareAnalysisLink">复制分享链接</a-doption>
            <a-doption @click="autoQuery = !autoQuery">{{ autoQuery ? '关闭自动查询' : '开启自动查询' }}</a-doption>
            <a-doption @click="olap.useCache = !olap.useCache">{{ olap.useCache ? '关闭查询缓存' : '开启查询缓存' }}</a-doption>
            <a-doption @click="resetOlap">重置当前分析</a-doption>
          </template>
        </a-dropdown>
        <a-button type="primary" size="small" :loading="loading" @click="runOlapQuery">
          <template #icon><icon-play-arrow /></template>
          执行分析
        </a-button>
      </a-space>
      <a-space v-else size="small">
        <a-tag size="small" bordered>Cmd/Ctrl + Enter</a-tag>
        <a-button size="small" :disabled="!sqlRows.length" @click="exportSqlCsv">导出 CSV</a-button>
        <a-button type="primary" size="small" :loading="sqlLoading" @click="runAdhocSql">
          <template #icon><icon-play-arrow /></template>
          执行只读 SQL
        </a-button>
      </a-space>
    </div>

    <!-- 模式一：多维分析 OLAP 工作台 -->
    <div v-if="mode === 'olap'" class="olap-layout">
      <!-- 左侧：语义模型字段树（支持原生拖拽） -->
      <div v-show="!sidebarCollapsed" class="dmp-card olap-sidebar">
        <div class="sidebar-section-label">数据模型</div>
        <a-select
          v-model="olap.modelCode"
          size="small"
          placeholder="选择语义模型"
          style="width: 100%; margin-bottom: 12px"
          @change="onModelChange"
        >
          <a-option v-for="ds in datasets" :key="ds.model_code" :value="ds.model_code">
            {{ ds.model_name }} ({{ ds.model_code }})
          </a-option>
        </a-select>

        <div class="drag-hint">提示：可直接拖拽字段到右侧配置架</div>

        <div class="sidebar-section-label">
          <span>维度字段</span>
          <span class="sidebar-count">{{ currentDimensions.length }}</span>
        </div>
        <div class="field-list">
          <div
            v-for="dim in currentDimensions"
            :key="dim.dim_code"
            class="field-item draggable"
            :class="{ active: olap.rowDims.includes(dim.dim_code) || olap.colDims.includes(dim.dim_code) }"
            draggable="true"
            @dragstart="onDragStart($event, 'dim', dim.dim_code, 'sidebar')"
          >
            <div class="field-item-main" :title="dim.description || dim.dim_code">
              <span class="field-badge dim">{{ dim.is_time_dim ? '时' : '维' }}</span>
              <span class="field-name">{{ dim.dim_name || dim.dim_code }}</span>
            </div>
            <div class="field-actions">
              <button
                type="button"
                class="mini-chip-btn"
                :class="{ on: olap.rowDims.includes(dim.dim_code) }"
                title="加入/移除行维度"
                @click="toggleRowDim(dim.dim_code)"
              >行</button>
              <button
                type="button"
                class="mini-chip-btn col-btn"
                :class="{ on: olap.colDims.includes(dim.dim_code) }"
                title="加入/移除透视列维度"
                @click="toggleColDim(dim.dim_code)"
              >列</button>
              <button
                type="button"
                class="mini-chip-btn filter-btn"
                title="添加到筛选条件"
                @click="addFilterForDim(dim.dim_code)"
              >筛</button>
            </div>
          </div>
          <a-empty v-if="!currentDimensions.length" description="暂无维度" />
        </div>

        <a-divider style="margin: 12px 0" />

        <div class="sidebar-section-label">
          <span>度量指标</span>
          <span class="sidebar-count">{{ currentMetrics.length }}</span>
        </div>
        <div class="field-list">
          <a-tooltip
            v-for="mt in currentMetrics"
            :key="mt.metric_code"
            position="right"
            :content="`${mt.biz_caliber || mt.metric_name}${mt.unit ? ' · 单位：' + mt.unit : ''}`"
          >
            <div
              class="field-item clickable draggable"
              :class="{ active: olap.metrics.includes(mt.metric_code) }"
              draggable="true"
              @dragstart="onDragStart($event, 'metric', mt.metric_code, 'sidebar')"
              @click="toggleMetric(mt.metric_code)"
            >
              <div class="field-item-main">
                <span class="field-badge metric">标</span>
                <span class="field-name">{{ mt.metric_name }}</span>
              </div>
              <span class="metric-unit">{{ mt.unit || '' }}</span>
            </div>
          </a-tooltip>
          <a-empty v-if="!currentMetrics.length" description="暂无指标" />
        </div>
      </div>

      <!-- 右侧：紧凑三列配置架 + 超大屏结果展示区 -->
      <div class="olap-main">
        <div v-show="!shelfCollapsed" class="dmp-card shelf-card">
          <!-- 紧凑三列拖拽配置架：行维度 | 透视列 | 度量指标 -->
          <div class="shelf-grid-3">
            <div
              class="shelf-box drop-zone"
              :class="{ 'drop-over': dragOverZone === 'rows' }"
              @dragover.prevent="dragOverZone = 'rows'"
              @dragleave="dragOverZone = ''"
              @drop="onDropShelf('rows')"
            >
              <span class="shelf-box-title">行维度</span>
              <div class="shelf-pills">
                <a-tag
                  v-for="(d, idx) in olap.rowDims"
                  :key="d"
                  color="arcoblue"
                  size="small"
                  closable
                  draggable="true"
                  class="draggable-pill"
                  @dragstart="onDragStart($event, 'dim', d, 'rows', idx)"
                  @dragover.prevent
                  @drop.stop="onDropPill('rows', idx)"
                  @close="toggleRowDim(d)"
                >
                  {{ dimNameMap[d] || d }}
                </a-tag>
                <span v-if="!olap.rowDims.length" class="shelf-placeholder">拖入或点击「行」</span>
              </div>
            </div>

            <div
              class="shelf-box drop-zone"
              :class="{ 'drop-over': dragOverZone === 'cols' }"
              @dragover.prevent="dragOverZone = 'cols'"
              @dragleave="dragOverZone = ''"
              @drop="onDropShelf('cols')"
            >
              <span class="shelf-box-title">透视列</span>
              <div class="shelf-pills">
                <a-tag
                  v-for="(d, idx) in olap.colDims"
                  :key="d"
                  color="purple"
                  size="small"
                  closable
                  draggable="true"
                  class="draggable-pill"
                  @dragstart="onDragStart($event, 'dim', d, 'cols', idx)"
                  @dragover.prevent
                  @drop.stop="onDropPill('cols', idx)"
                  @close="toggleColDim(d)"
                >
                  {{ dimNameMap[d] || d }}
                </a-tag>
                <span v-if="!olap.colDims.length" class="shelf-placeholder">拖入生成交叉表</span>
              </div>
            </div>

            <div
              class="shelf-box drop-zone"
              :class="{ 'drop-over': dragOverZone === 'metrics' }"
              @dragover.prevent="dragOverZone = 'metrics'"
              @dragleave="dragOverZone = ''"
              @drop="onDropShelf('metrics')"
            >
              <span class="shelf-box-title">度量指标</span>
              <div class="shelf-pills">
                <a-tag
                  v-for="m in olap.metrics"
                  :key="m"
                  color="green"
                  size="small"
                  closable
                  @close="toggleMetric(m)"
                >
                  {{ metricNameMap[m] || m }}
                </a-tag>
                <span v-if="!olap.metrics.length" class="shelf-placeholder">拖入或点击指标</span>
              </div>
            </div>
          </div>

          <!-- 单行精简参数控制条 + 按需筛选开关 -->
          <div class="olap-controls">
            <a-space wrap size="mini">
              <span class="ctrl-item">
                <span class="ctrl-label">日期</span>
                <a-range-picker
                  v-model="dateRangeModel"
                  size="mini"
                  allow-clear
                  style="width: 214px"
                  value-format="YYYY-MM-DD"
                  :placeholder="['开始日期', '结束日期']"
                />
                <a-dropdown trigger="click">
                  <a-button size="mini">预设 ▾</a-button>
                  <template #content>
                    <a-doption @click="applyDatePreset('7d')">近 7 天</a-doption>
                    <a-doption @click="applyDatePreset('30d')">近 30 天</a-doption>
                    <a-doption @click="applyDatePreset('nov')">2026 年 11 月</a-doption>
                    <a-doption @click="applyDatePreset('all')">不限时间</a-doption>
                  </template>
                </a-dropdown>
              </span>
              <a-select v-model="olap.timeGranularity" size="mini" allow-clear placeholder="粒度" style="width: 72px">
                <a-option value="day">按日</a-option>
                <a-option value="week">按周</a-option>
                <a-option value="month">按月</a-option>
                <a-option value="quarter">按季</a-option>
                <a-option value="year">按年</a-option>
              </a-select>
              <a-select v-model="olap.compareType" size="mini" allow-clear placeholder="对比" style="width: 82px">
                <a-option value="YOY">同比 YOY</a-option>
                <a-option value="MOM">环比 MOM</a-option>
              </a-select>
              <a-select v-model="olap.orderBy" size="mini" allow-clear placeholder="排序" style="width: 96px">
                <a-option v-for="m in olap.metrics" :key="m" :value="m">{{ metricNameMap[m] || m }}</a-option>
                <a-option v-for="d in [...olap.rowDims, ...olap.colDims]" :key="d" :value="d">{{ dimNameMap[d] || d }}</a-option>
              </a-select>
              <a-select v-if="olap.orderBy" v-model="olap.orderDir" size="mini" style="width: 58px">
                <a-option value="DESC">降序</a-option>
                <a-option value="ASC">升序</a-option>
              </a-select>
              <a-select v-model="olap.limit" size="mini" style="width: 82px">
                <a-option :value="50">Top 50</a-option>
                <a-option :value="100">Top 100</a-option>
                <a-option :value="500">Top 500</a-option>
                <a-option :value="2000">Top 2000</a-option>
              </a-select>
              <a-button size="mini" type="dashed" @click="addFilterForDim(currentDimensions[0]?.dim_code || '')">
                + 维度筛选{{ olap.filters.length ? `(${olap.filters.length})` : '' }}
              </a-button>
              <a-button size="mini" type="dashed" @click="addHavingFilter">
                + 指标阈值{{ olap.having.length ? `(${olap.having.length})` : '' }}
              </a-button>
            </a-space>
          </div>

          <!-- 仅在存在筛选条件时按需展开，平时零占位 -->
          <div v-if="olap.filters.length || olap.having.length" class="shelf-filters-inline">
            <div v-for="(flt, idx) in olap.filters" :key="'f_' + idx" class="filter-pill">
              <a-select
                v-model="flt.dim"
                size="mini"
                style="width: 100px"
                placeholder="维度"
                @change="ensureDimCandidates(flt.dim)"
              >
                <a-option v-for="dim in currentDimensions" :key="dim.dim_code" :value="dim.dim_code">
                  {{ dim.dim_name || dim.dim_code }}
                </a-option>
              </a-select>
              <span class="filter-eq">IN</span>
              <a-select
                v-model="flt.values"
                size="mini"
                multiple
                allow-create
                allow-search
                :max-tag-count="2"
                style="min-width: 130px; max-width: 220px"
                placeholder="选值"
                @focus="ensureDimCandidates(flt.dim)"
                @change="syncFilterValue(flt)"
              >
                <a-option v-for="v in (dimCandidates[flt.dim] || [])" :key="v" :value="v">{{ v }}</a-option>
              </a-select>
              <a-button size="mini" type="text" status="danger" @click="removeFilter(idx)">×</a-button>
            </div>

            <div v-for="(hv, idx) in olap.having" :key="'h_' + idx" class="filter-pill">
              <a-select v-model="hv.metric" size="mini" style="width: 100px" placeholder="指标" @change="scheduleAutoQuery">
                <a-option v-for="m in olap.metrics" :key="m" :value="m">{{ metricNameMap[m] || m }}</a-option>
              </a-select>
              <a-select v-model="hv.op" size="mini" style="width: 54px" @change="scheduleAutoQuery">
                <a-option value=">">&gt;</a-option>
                <a-option value=">=">&ge;</a-option>
                <a-option value="<">&lt;</a-option>
                <a-option value="<=">&le;</a-option>
                <a-option value="=">=</a-option>
              </a-select>
              <a-input-number v-model="hv.value" size="mini" style="width: 84px" placeholder="阈值" @change="scheduleAutoQuery" />
              <a-button size="mini" type="text" status="danger" @click="removeHaving(idx)">×</a-button>
            </div>
          </div>

          <!-- 下钻面包屑条 -->
          <div v-if="drillStack.length" class="drill-bar">
            <span style="font-size: 12px; font-weight: 600; color: #165dff">下钻路径：</span>
            <a-tag v-for="(step, idx) in drillStack" :key="idx" size="small" color="arcoblue" bordered>
              {{ dimNameMap[step.dim] || step.dim }} = {{ step.val }}
            </a-tag>
            <a-button size="mini" type="text" @click="drillBack">← 返回上一级</a-button>
          </div>
        </div>

        <!-- 超大屏查询结果与多维可视化区 -->
        <div class="dmp-card result-card">
          <!-- 单行融合摘要条（核心指标合计 + 性能元数据） -->
          <div v-if="summaryKpis.length || queryMeta" class="result-summary-bar">
            <div class="rs-kpis">
              <span v-for="kpi in summaryKpis" :key="kpi.key" class="rs-kpi-chip" :title="`均值 ${formatNum(kpi.avg)} · 峰值 ${formatNum(kpi.max)}`">
                <span class="rs-kpi-name">{{ kpi.label }}</span>
                <strong class="rs-kpi-val">{{ formatNum(kpi.sum) }}</strong>
              </span>
            </div>
            <a-space v-if="queryMeta" size="mini" wrap>
              <a-tag size="small" color="green" bordered>{{ queryMeta.durationMs }} ms</a-tag>
              <a-tag size="small" :color="queryMeta.hitCache ? 'arcoblue' : 'gray'" bordered>
                {{ queryMeta.hitCache ? '缓存命中' : '实时计算' }}
              </a-tag>
              <a-tag size="small" :color="queryMeta.hitPreAgg ? 'purple' : 'gray'" bordered>
                {{ queryMeta.hitPreAgg || '动态 Join' }}
              </a-tag>
              <a-tag size="small" bordered>{{ queryMeta.rowCount }} 行</a-tag>
            </a-space>
          </div>

          <a-tabs v-model:active-key="resultTab" type="rounded" size="small">
            <!-- 1. 交叉透视表（支持多列嵌套合并表头 + 多指标并列 + 行布局切换） -->
            <a-tab-pane key="pivot" title="交叉透视表">
              <div v-if="pivotData" class="pivot-wrap">
                <div class="pivot-toolbar">
                  <span style="font-size: 12px; color: var(--dmp-text-secondary)">
                    行：<b>{{ pivotData.rowLabel }}</b> × 列：<b>{{ pivotData.colLabel }}</b>
                    <a-tag v-if="pivotData.truncatedCols" size="small" color="orange" bordered style="margin-left: 8px">
                      列组合过多，已截断至前 120 列（共 {{ pivotData.totalColCount }} 列）
                    </a-tag>
                    <span v-else style="margin-left: 8px; opacity: 0.7">
                      （{{ pivotData.hasMultiRowDims && pivotRowLayout === 'tree' ? '点击一级行分组可折叠，' : '' }}点击行头可下钻）
                    </span>
                  </span>
                  <a-space size="small" wrap>
                    <a-radio-group v-if="pivotData.hasMultiRowDims" v-model="pivotRowLayout" type="button" size="mini">
                      <a-radio value="tree">树形折叠</a-radio>
                      <a-radio value="tabular">平铺表格</a-radio>
                    </a-radio-group>
                    <a-checkbox v-model="pivotHeatmap"><span style="font-size: 12px">热力色阶</span></a-checkbox>
                    <a-checkbox v-model="pivotShowPct"><span style="font-size: 12px">占比 %</span></a-checkbox>
                    <a-select
                      v-model="pivotSelectedMetrics"
                      size="mini"
                      multiple
                      :max-tag-count="2"
                      style="min-width: 170px; max-width: 280px"
                      placeholder="选择并列指标"
                    >
                      <a-option v-for="m in numericColumns" :key="m" :value="m">
                        {{ metricNameMap[m] || m }}
                      </a-option>
                    </a-select>
                    <a-button size="mini" type="outline" @click="exportPivotCsv">导出透视表</a-button>
                  </a-space>
                </div>
                <div class="pivot-table-scroll">
                  <table class="pivot-table">
                    <thead>
                      <tr v-for="(hRow, lvlIdx) in pivotData.colHeaderRows" :key="'hr_' + lvlIdx">
                        <template v-if="lvlIdx === 0">
                          <template v-if="pivotData.hasMultiRowDims && pivotRowLayout === 'tabular'">
                            <th
                              v-for="(rName, rIdx) in pivotData.rowDimNames"
                              :key="'rc_' + rIdx"
                              class="pivot-corner"
                              :rowspan="pivotData.headerRowCount"
                            >
                              {{ rName }}
                            </th>
                          </template>
                          <th v-else class="pivot-corner" :rowspan="pivotData.headerRowCount">
                            {{ pivotData.rowLabel }} \ {{ pivotData.colLabel }}
                          </th>
                        </template>
                        <th
                          v-for="(cell, cIdx) in hRow"
                          :key="`hc_${lvlIdx}_${cIdx}`"
                          :colspan="cell.span"
                          style="text-align: center"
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
                          <th v-for="m in pivotData.metrics" :key="col + '_' + m" class="pivot-sub-th">
                            {{ metricNameMap[m] || m }}
                          </th>
                        </template>
                        <th v-for="m in pivotData.metrics" :key="'tot_' + m" class="pivot-sub-th pivot-total-col">
                          {{ metricNameMap[m] || m }}
                        </th>
                      </tr>
                    </thead>
                    <tbody v-if="pivotData.hasMultiRowDims && pivotRowLayout === 'tabular'">
                      <tr v-for="rowItem in pivotData.tabularRows" :key="'tab_' + rowItem.rk">
                        <template v-for="(val, dimIdx) in rowItem.tuple" :key="'tdim_' + dimIdx">
                          <td
                            v-if="dimIdx > 0 || rowItem.firstColSpan > 0"
                            :rowspan="dimIdx === 0 ? rowItem.firstColSpan : 1"
                            class="pivot-row-head drill-link"
                            title="点击按此值下钻"
                            @click="drillIntoValue(dimIdx === 0 ? val : rowItem.rk)"
                          >
                            {{ val }}
                          </td>
                        </template>
                        <template v-for="ck in pivotData.colKeys" :key="rowItem.rk + '_t_' + ck">
                          <td
                            v-for="m in pivotData.metrics"
                            :key="rowItem.rk + '_t_' + ck + '_' + m"
                            class="pivot-cell"
                            :style="pivotCellStyle(rowItem.cells[ck]?.[m], pivotData.maxByMetric[m])"
                          >
                            <div>{{ formatNum(rowItem.cells[ck]?.[m]) }}</div>
                            <div v-if="pivotShowPct && rowItem.cells[ck]?.[m]" class="pivot-pct">
                              {{ ((rowItem.cells[ck][m] / Math.max(pivotData.grandTotals[m], 1)) * 100).toFixed(1) }}%
                            </div>
                          </td>
                        </template>
                        <td v-for="m in pivotData.metrics" :key="rowItem.rk + '_trt_' + m" class="pivot-total-cell">
                          {{ formatNum(rowItem.rowTotals[m]) }}
                        </td>
                      </tr>
                    </tbody>
                    <tbody v-else>
                      <template v-for="grp in pivotData.groups" :key="grp.key">
                        <!-- 多级行维度时显示可折叠一级分组小计行 -->
                        <tr v-if="pivotData.hasMultiRowDims" class="pivot-group-row">
                          <td class="pivot-row-head pivot-group-head" @click="togglePivotGroup(grp.key)">
                            <span class="pivot-toggle-icon">{{ collapsedPivotGroups[grp.key] ? '▸' : '▾' }}</span>
                            <span>{{ grp.key }}</span>
                            <span class="pivot-group-cnt">({{ grp.children.length }})</span>
                          </td>
                          <template v-for="ck in pivotData.colKeys" :key="grp.key + '_' + ck">
                            <td v-for="m in pivotData.metrics" :key="grp.key + '_' + ck + '_' + m" class="pivot-group-cell">
                              {{ formatNum(grp.totals[ck]?.[m]) }}
                            </td>
                          </template>
                          <td v-for="m in pivotData.metrics" :key="grp.key + '_rt_' + m" class="pivot-total-cell">
                            {{ formatNum(grp.rowTotals[m]) }}
                          </td>
                        </tr>

                        <!-- 明细行（单级行维度直接显示，多级行维度展开时显示） -->
                        <template v-if="!pivotData.hasMultiRowDims || !collapsedPivotGroups[grp.key]">
                          <tr v-for="rowItem in grp.children" :key="rowItem.rk">
                            <td
                              class="pivot-row-head drill-link"
                              :style="pivotData.hasMultiRowDims ? { paddingLeft: '26px' } : {}"
                              title="点击按此值下钻"
                              @click="drillIntoValue(rowItem.rk)"
                            >
                              {{ pivotData.hasMultiRowDims ? rowItem.subLabel : rowItem.rk }}
                            </td>
                            <template v-for="ck in pivotData.colKeys" :key="rowItem.rk + '_' + ck">
                              <td
                                v-for="m in pivotData.metrics"
                                :key="rowItem.rk + '_' + ck + '_' + m"
                                class="pivot-cell"
                                :style="pivotCellStyle(rowItem.cells[ck]?.[m], pivotData.maxByMetric[m])"
                              >
                                <div>{{ formatNum(rowItem.cells[ck]?.[m]) }}</div>
                                <div v-if="pivotShowPct && rowItem.cells[ck]?.[m]" class="pivot-pct">
                                  {{ ((rowItem.cells[ck][m] / Math.max(pivotData.grandTotals[m], 1)) * 100).toFixed(1) }}%
                                </div>
                              </td>
                            </template>
                            <td v-for="m in pivotData.metrics" :key="rowItem.rk + '_rt_' + m" class="pivot-total-cell">
                              {{ formatNum(rowItem.rowTotals[m]) }}
                            </td>
                          </tr>
                        </template>
                      </template>
                    </tbody>
                    <tfoot>
                      <tr>
                        <td
                          class="pivot-row-head"
                          :colspan="pivotData.hasMultiRowDims && pivotRowLayout === 'tabular' ? pivotData.rowDimNames.length : 1"
                        >
                          列汇总
                        </td>
                        <template v-for="ck in pivotData.colKeys" :key="'ft_' + ck">
                          <td v-for="m in pivotData.metrics" :key="'ft_' + ck + '_' + m" class="pivot-total-cell">
                            {{ formatNum(pivotData.colTotals[ck]?.[m]) }}
                          </td>
                        </template>
                        <td v-for="m in pivotData.metrics" :key="'gt_' + m" class="pivot-grand-total">
                          {{ formatNum(pivotData.grandTotals[m]) }}
                        </td>
                      </tr>
                    </tfoot>
                  </table>
                </div>
              </div>
              <a-empty
                v-else
                description="请至少选择 1 个行维度和 1 个透视列维度（或 2 个以上维度）以生成二维交叉透视表"
              />
            </a-tab-pane>

            <!-- 2. 明细数据表（含快速表计算 & 同比环比） -->
            <a-tab-pane key="table" title="明细数据表">
              <div v-if="queryRows.length" class="pivot-toolbar">
                <a-space size="small">
                  <span style="font-size: 12px; color: var(--dmp-text-secondary)">快速表计算：</span>
                  <a-radio-group v-model="tableCalcMode" type="button" size="mini">
                    <a-radio value="none">关闭</a-radio>
                    <a-radio value="rank">排名 Rank</a-radio>
                    <a-radio value="running">累计求和</a-radio>
                    <a-radio value="share">总计占比 %</a-radio>
                  </a-radio-group>
                </a-space>
                <a-select v-if="tableCalcMode !== 'none'" v-model="activeVisualMetric" size="mini" style="width: 140px">
                  <a-option v-for="m in numericColumns" :key="m" :value="m">
                    计算列：{{ metricNameMap[m] || m }}
                  </a-option>
                </a-select>
              </div>
              <a-table
                :data="computedDetailRows"
                :pagination="{ pageSize: 20 }"
                size="small"
                :bordered="{ wrapper: true, cell: false }"
                :scroll="{ x: 'max-content', y: 480 }"
              >
                <template #columns>
                  <a-table-column
                    v-for="col in detailTableKeys"
                    :key="col"
                    :title="detailColTitle(col)"
                    :data-index="col"
                    :sortable="{ sortDirections: ['ascend', 'descend'] }"
                  >
                    <template #cell="{ record }">
                      <template v-if="col.endsWith('_growth_rate')">
                        <a-tag
                          v-if="record[col] !== null && record[col] !== undefined"
                          size="small"
                          :color="Number(record[col]) >= 0 ? 'green' : 'red'"
                          bordered
                        >
                          {{ Number(record[col]) >= 0 ? '+' : '' }}{{ (Number(record[col]) * 100).toFixed(2) }}%
                          {{ Number(record[col]) >= 0 ? '▲' : '▼' }}
                        </a-tag>
                        <span v-else>-</span>
                      </template>
                      <a-tag v-else-if="col === '_calc_rank'" size="small" color="arcoblue" bordered>
                        #{{ record[col] }}
                      </a-tag>
                      <span v-else-if="col === '_calc_share'" style="font-weight: 600; color: #722ed1">
                        {{ record[col] }}%
                      </span>
                      <span v-else-if="typeof record[col] === 'number'" style="font-variant-numeric: tabular-nums">
                        {{ formatNum(record[col]) }}
                      </span>
                      <span v-else>{{ record[col] ?? '-' }}</span>
                    </template>
                  </a-table-column>
                </template>
              </a-table>
            </a-tab-pane>

            <!-- 3. 多维图表（柱状 / 多系列折线 / 环形占比 / 双轴组合 + 导出 PNG） -->
            <a-tab-pane key="chart" title="多维图表">
              <div v-if="chartSeries.length" class="chart-panel">
                <div class="pivot-toolbar">
                  <a-radio-group v-model="chartKind" type="button" size="mini">
                    <a-radio value="bar">柱状图</a-radio>
                    <a-radio value="line">多系列折线</a-radio>
                    <a-radio value="donut">环形占比</a-radio>
                    <a-radio value="combo">柱折组合</a-radio>
                  </a-radio-group>
                  <a-space size="small">
                    <a-select v-model="activeVisualMetric" size="mini" style="width: 140px">
                      <a-option v-for="m in numericColumns" :key="m" :value="m">
                        主指标：{{ metricNameMap[m] || m }}
                      </a-option>
                    </a-select>
                    <a-button size="mini" type="outline" @click="exportChartPng">导出 PNG</a-button>
                  </a-space>
                </div>

                <!-- 1) 柱状图 -->
                <div v-if="chartKind === 'bar'" class="mini-bar-chart">
                  <div
                    v-for="(item, idx) in chartSeries"
                    :key="idx"
                    class="mini-bar-row clickable-bar"
                    title="点击按首个维度值下钻"
                    @click="drillIntoValue(item.primaryVal)"
                  >
                    <div class="mini-bar-label" :title="item.label">{{ item.label }}</div>
                    <div class="mini-bar-track">
                      <div class="mini-bar-fill" :style="{ width: `${item.pct}%` }" />
                    </div>
                    <div class="mini-bar-val">{{ formatNum(item.raw) }}</div>
                  </div>
                </div>

                <!-- 2) 多系列 SVG 趋势折线图 -->
                <div v-else-if="chartKind === 'line'" class="svg-line-wrap">
                  <div v-if="multiSeriesChart.series.length > 1" class="chart-legend">
                    <span v-for="s in multiSeriesChart.series" :key="s.name" class="legend-item">
                      <span class="legend-dot" :style="{ background: s.color }" />
                      {{ s.name }}
                    </span>
                  </div>
                  <svg ref="activeChartSvg" viewBox="0 0 760 250" class="line-svg" xmlns="http://www.w3.org/2000/svg">
                    <line v-for="y in [26, 82, 138, 195]" :key="y" x1="48" :y1="y" x2="736" :y2="y" stroke="#e5e6eb" stroke-dasharray="3 3" />
                    <g v-for="s in multiSeriesChart.series" :key="s.name">
                      <path v-if="multiSeriesChart.series.length === 1" :d="s.areaPath" fill="rgba(22, 93, 255, 0.10)" />
                      <path :d="s.path" fill="none" :stroke="s.color" stroke-width="2.4" stroke-linejoin="round" />
                      <circle v-for="(pt, idx) in s.points" :key="idx" :cx="pt.x" :cy="pt.y" r="3.8" fill="#ffffff" :stroke="s.color" stroke-width="2">
                        <title>{{ s.name }} · {{ pt.xLabel }}: {{ formatNum(pt.raw) }}</title>
                      </circle>
                    </g>
                    <g v-for="(xl, idx) in multiSeriesChart.xLabels" :key="`xl-${idx}`">
                      <text
                        v-if="multiSeriesChart.xLabels.length <= 14 || idx % Math.ceil(multiSeriesChart.xLabels.length / 8) === 0"
                        :x="xl.x"
                        y="222"
                        text-anchor="middle"
                        font-size="10"
                        fill="#86909c"
                      >
                        {{ xl.shortLabel }}
                      </text>
                    </g>
                  </svg>
                </div>

                <!-- 3) SVG 环形占比图 (Donut) -->
                <div v-else-if="chartKind === 'donut'" class="donut-layout">
                  <svg ref="activeChartSvg" viewBox="0 0 260 260" class="donut-svg" xmlns="http://www.w3.org/2000/svg">
                    <circle
                      v-for="(seg, idx) in donutSegments"
                      :key="idx"
                      cx="130"
                      cy="130"
                      r="92"
                      fill="none"
                      :stroke="seg.color"
                      stroke-width="34"
                      :stroke-dasharray="`${seg.dash} ${seg.gap}`"
                      :stroke-dashoffset="seg.offset"
                      transform="rotate(-90 130 130)"
                    >
                      <title>{{ seg.label }}: {{ formatNum(seg.raw) }} ({{ seg.pct }}%)</title>
                    </circle>
                    <text x="130" y="124" text-anchor="middle" font-size="11" fill="#86909c">总计</text>
                    <text x="130" y="146" text-anchor="middle" font-size="16" font-weight="700" fill="#1d2129">
                      {{ formatNum(donutTotal) }}
                    </text>
                  </svg>
                  <div class="donut-legend">
                    <div v-for="(seg, idx) in donutSegments" :key="idx" class="donut-legend-row">
                      <span class="legend-dot" :style="{ background: seg.color }" />
                      <span class="dl-name" :title="seg.label">{{ seg.label }}</span>
                      <span class="dl-pct">{{ seg.pct }}%</span>
                      <span class="dl-val">{{ formatNum(seg.raw) }}</span>
                    </div>
                  </div>
                </div>

                <!-- 4) SVG 双轴柱折组合图 (Combo) -->
                <div v-else class="svg-line-wrap">
                  <div class="chart-legend">
                    <span class="legend-item">
                      <span class="legend-dot" style="background: #165dff" />
                      柱状：{{ metricNameMap[comboChart.barMetric] || comboChart.barMetric }}
                    </span>
                    <span v-if="comboChart.lineMetric" class="legend-item">
                      <span class="legend-dot" style="background: #ff7d00" />
                      折线：{{ metricNameMap[comboChart.lineMetric] || comboChart.lineMetric }}
                    </span>
                  </div>
                  <svg ref="activeChartSvg" viewBox="0 0 760 250" class="line-svg" xmlns="http://www.w3.org/2000/svg">
                    <line v-for="y in [26, 82, 138, 195]" :key="y" x1="48" :y1="y" x2="736" :y2="y" stroke="#e5e6eb" stroke-dasharray="3 3" />
                    <g v-for="(b, idx) in comboChart.bars" :key="`cb-${idx}`">
                      <rect :x="b.x - b.w / 2" :y="b.y" :width="b.w" :height="b.h" rx="4" fill="rgba(22, 93, 255, 0.72)">
                        <title>{{ b.label }} · {{ comboChart.barMetric }}: {{ formatNum(b.raw) }}</title>
                      </rect>
                      <text :x="b.x" y="220" text-anchor="middle" font-size="10" fill="#86909c">{{ b.shortLabel }}</text>
                    </g>
                    <path v-if="comboChart.linePath" :d="comboChart.linePath" fill="none" stroke="#ff7d00" stroke-width="2.5" />
                    <circle
                      v-for="(pt, idx) in comboChart.linePoints"
                      :key="`cp-${idx}`"
                      :cx="pt.x"
                      :cy="pt.y"
                      r="4"
                      fill="#ffffff"
                      stroke="#ff7d00"
                      stroke-width="2"
                    >
                      <title>{{ pt.label }} · {{ comboChart.lineMetric }}: {{ formatNum(pt.raw) }}</title>
                    </circle>
                  </svg>
                </div>
              </div>
              <a-empty v-else description="当前查询结果无数值指标列可绘图" />
            </a-tab-pane>

            <!-- 4. 编译 SQL 诊断 -->
            <a-tab-pane key="sql" title="编译 SQL 诊断">
              <div style="display: flex; justify-content: flex-end; margin-bottom: 8px">
                <a-button size="mini" @click="copyCompiledSql">复制 SQL</a-button>
              </div>
              <div class="dmp-code-block">{{ queryMeta?.compiledSql || '-- 点击「执行分析」查看编译后的语义 SQL' }}</div>
            </a-tab-pane>
          </a-tabs>
        </div>
      </div>
    </div>

    <!-- 模式二：即席 SQL 查询（左侧库表树 + ${参数}动态模板 + 一键可视化 + 历史） -->
    <div v-else class="sql-layout">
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

          <!-- 自动识别的 SQL 动态参数输入框 -->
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

            <a-tab-pane key="viz" title="透视与多维图表">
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

                <div v-if="sqlVizType === 'bar'" class="mini-bar-chart">
                  <div v-for="(b, idx) in sqlChartBars" :key="idx" class="mini-bar-row">
                    <div class="mini-bar-label" :title="b.label">{{ b.label }}</div>
                    <div class="mini-bar-track"><div class="mini-bar-fill" :style="{ width: `${b.pct}%` }" /></div>
                    <div class="mini-bar-val">{{ formatNum(b.raw) }}</div>
                  </div>
                </div>

                <div v-else-if="sqlVizType === 'line'" class="svg-line-wrap">
                  <svg viewBox="0 0 760 250" class="line-svg" xmlns="http://www.w3.org/2000/svg">
                    <line v-for="y in [26, 82, 138, 195]" :key="y" x1="48" :y1="y" x2="736" :y2="y" stroke="#e5e6eb" stroke-dasharray="3 3" />
                    <path v-if="sqlLineData.areaPath" :d="sqlLineData.areaPath" fill="rgba(22, 93, 255, 0.10)" />
                    <path v-if="sqlLineData.path" :d="sqlLineData.path" fill="none" stroke="#165dff" stroke-width="2.4" stroke-linejoin="round" />
                    <circle v-for="(pt, idx) in sqlLineData.points" :key="idx" :cx="pt.x" :cy="pt.y" r="3.8" fill="#ffffff" stroke="#165dff" stroke-width="2">
                      <title>{{ pt.label }}: {{ formatNum(pt.raw) }}</title>
                    </circle>
                    <g v-for="(pt, idx) in sqlLineData.points" :key="'sxl-' + idx">
                      <text
                        v-if="sqlLineData.points.length <= 14 || idx % Math.ceil(sqlLineData.points.length / 8) === 0"
                        :x="pt.x" y="222" text-anchor="middle" font-size="10" fill="#86909c"
                      >{{ pt.shortLabel }}</text>
                    </g>
                  </svg>
                </div>

                <div v-else-if="sqlVizType === 'donut'" class="donut-layout">
                  <svg viewBox="0 0 260 260" class="donut-svg" xmlns="http://www.w3.org/2000/svg">
                    <circle
                      v-for="(seg, idx) in sqlDonutData.segments"
                      :key="idx"
                      cx="130" cy="130" r="92" fill="none"
                      :stroke="seg.color" stroke-width="34"
                      :stroke-dasharray="`${seg.dash} ${seg.gap}`"
                      :stroke-dashoffset="seg.offset"
                      transform="rotate(-90 130 130)"
                    >
                      <title>{{ seg.label }}: {{ formatNum(seg.raw) }} ({{ seg.pct }}%)</title>
                    </circle>
                    <text x="130" y="124" text-anchor="middle" font-size="11" fill="#86909c">总计</text>
                    <text x="130" y="146" text-anchor="middle" font-size="16" font-weight="700" fill="#1d2129">
                      {{ formatNum(sqlDonutData.total) }}
                    </text>
                  </svg>
                  <div class="donut-legend">
                    <div v-for="(seg, idx) in sqlDonutData.segments" :key="idx" class="donut-legend-row">
                      <span class="legend-dot" :style="{ background: seg.color }" />
                      <span class="dl-name" :title="seg.label">{{ seg.label }}</span>
                      <span class="dl-pct">{{ seg.pct }}%</span>
                      <span class="dl-val">{{ formatNum(seg.raw) }}</span>
                    </div>
                  </div>
                </div>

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
                          {{ formatNum(sqlPivotData.matrix[rk]?.[ck]) }}
                        </td>
                        <td class="pivot-total-cell">{{ formatNum(sqlPivotData.rowTotals[rk]) }}</td>
                      </tr>
                    </tbody>
                    <tfoot>
                      <tr>
                        <td class="pivot-row-head">列汇总</td>
                        <td v-for="ck in sqlPivotData.colKeys" :key="ck" class="pivot-total-cell">
                          {{ formatNum(sqlPivotData.colTotals[ck]) }}
                        </td>
                        <td class="pivot-grand-total">{{ formatNum(sqlPivotData.grandTotal) }}</td>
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

    <!-- 保存为数据应用弹窗 -->
    <a-modal v-model:visible="saveModalVisible" title="保存为数据应用卡片" ok-text="保存并发布" @ok="confirmSaveApp">
      <a-form :model="saveForm" layout="vertical" size="small">
        <a-form-item label="应用名称" required>
          <a-input v-model="saveForm.name" placeholder="例如：华东区渠道成交交叉分析" />
        </a-form-item>
        <a-form-item label="应用说明">
          <a-textarea v-model="saveForm.description" :auto-size="{ minRows: 2, maxRows: 4 }" placeholder="简要说明该分析卡片的业务场景" />
        </a-form-item>
        <a-form-item label="默认展示形态">
          <a-radio-group v-model="saveForm.chartType" type="button">
            <a-radio value="pivot">交叉透视表</a-radio>
            <a-radio value="bar">柱状图</a-radio>
            <a-radio value="line">折线图</a-radio>
            <a-radio value="table">明细表</a-radio>
          </a-radio-group>
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import {
  buildMetricQueryPayload,
  saveDataApp,
  type SavedDataApp,
} from '../utils/dataAppsStore';

interface UiFilterItem {
  dim: string;
  value: string;
  values: string[];
}

interface UiHavingItem {
  metric: string;
  op: string;
  value: number | undefined;
}

interface SqlHistoryItem {
  time: string;
  dsCode: string;
  sql: string;
  rowCount: number;
  durationMs: number;
}

const SQL_HISTORY_KEY = 'mini-dmp-sql-history-v1';
const SERIES_COLORS = ['#165dff', '#0fc6c2', '#722ed1', '#ff7d00', '#00b42a', '#f53f3f'];

const props = defineProps<{ initialApp?: SavedDataApp | null; allowHashRestore?: boolean }>();
const emit = defineEmits<{ (e: 'navigate', menu: string): void; (e: 'mode-change', mode: 'olap' | 'sql'): void }>();

const mode = ref<'olap' | 'sql'>('olap');
watch(mode, (val) => emit('mode-change', val));
const sidebarCollapsed = ref(false);
const shelfCollapsed = ref(false);
const autoQuery = ref(true);
const datasets = ref<any[]>([]);
const datasources = ref<any[]>([]);
const loading = ref(false);
const exportingStream = ref(false);
const queryRows = ref<any[]>([]);
const queryMeta = ref<any>(null);
const resultTab = ref<'pivot' | 'table' | 'chart' | 'sql'>('pivot');
const chartKind = ref<'bar' | 'line' | 'donut' | 'combo'>('bar');
const tableCalcMode = ref<'none' | 'rank' | 'running' | 'share'>('none');
const pivotHeatmap = ref(true);
const pivotShowPct = ref(false);
const pivotRowLayout = ref<'tree' | 'tabular'>('tree');
const activeVisualMetric = ref<string>('');
const pivotSelectedMetrics = ref<string[]>(['pay_amount', 'paid_order_cnt']);
const collapsedPivotGroups = reactive<Record<string, boolean>>({});
const activeChartSvg = ref<SVGSVGElement | null>(null);
const simRole = ref('');
const simRegion = ref('华东区');

// Drag & Drop state
const dragState = reactive<{ kind: 'dim' | 'metric' | ''; code: string; from: string; fromIdx: number }>({
  kind: '',
  code: '',
  from: '',
  fromIdx: -1,
});
const dragOverZone = ref('');

const dimCandidates = reactive<Record<string, string[]>>({});
const drillStack = ref<Array<{ dim: string; val: string; prevRowDims: string[] }>>([]);

const olap = reactive({
  modelCode: 'sm_trade_order',
  rowDims: ['region_name'] as string[],
  colDims: ['channel'] as string[],
  metrics: ['pay_amount', 'paid_order_cnt'] as string[],
  filters: [] as UiFilterItem[],
  having: [] as UiHavingItem[],
  startDate: '2026-11-01',
  endDate: '2026-11-30',
  timeGranularity: '' as string | undefined,
  compareType: '' as string | undefined,
  orderBy: '' as string | undefined,
  orderDir: 'DESC' as string,
  limit: 500,
  useCache: true,
});

// SQL mode state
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

// Save modal
const saveModalVisible = ref(false);
const saveForm = reactive({
  name: '',
  description: '',
  chartType: 'pivot' as 'pivot' | 'bar' | 'line' | 'table',
});

let autoTimer: number | null = null;
function scheduleAutoQuery() {
  if (!autoQuery.value || mode.value !== 'olap') return;
  if (autoTimer) window.clearTimeout(autoTimer);
  autoTimer = window.setTimeout(() => runOlapQuery(), 320);
}

// Drag & Drop Handlers
function onDragStart(e: DragEvent, kind: 'dim' | 'metric', code: string, from: string, fromIdx = -1) {
  dragState.kind = kind;
  dragState.code = code;
  dragState.from = from;
  dragState.fromIdx = fromIdx;
  if (e.dataTransfer) {
    e.dataTransfer.effectAllowed = 'move';
    e.dataTransfer.setData('text/plain', code);
  }
}

function onDropShelf(zone: 'rows' | 'cols' | 'metrics' | 'filters' | 'having') {
  dragOverZone.value = '';
  const { kind, code } = dragState;
  if (!code) return;
  if (zone === 'rows' && kind === 'dim') {
    olap.colDims = olap.colDims.filter((c) => c !== code);
    if (!olap.rowDims.includes(code)) olap.rowDims.push(code);
    scheduleAutoQuery();
  } else if (zone === 'cols' && kind === 'dim') {
    olap.rowDims = olap.rowDims.filter((r) => r !== code);
    if (!olap.colDims.includes(code)) olap.colDims.push(code);
    scheduleAutoQuery();
  } else if (zone === 'metrics' && kind === 'metric') {
    if (!olap.metrics.includes(code)) {
      olap.metrics.push(code);
      scheduleAutoQuery();
    }
  } else if (zone === 'filters' && kind === 'dim') {
    addFilterForDim(code);
  } else if (zone === 'having' && kind === 'metric') {
    if (!olap.metrics.includes(code)) olap.metrics.push(code);
    olap.having.push({ metric: code, op: '>', value: 0 });
  }
}

function onDropPill(targetZone: 'rows' | 'cols', targetIdx: number) {
  dragOverZone.value = '';
  const { kind, code, from, fromIdx } = dragState;
  if (kind !== 'dim' || !code) return;
  if (from === targetZone && fromIdx >= 0 && fromIdx !== targetIdx) {
    const arr = targetZone === 'rows' ? olap.rowDims : olap.colDims;
    const [moved] = arr.splice(fromIdx, 1);
    arr.splice(targetIdx, 0, moved);
    scheduleAutoQuery();
  } else {
    onDropShelf(targetZone);
  }
}

const currentDataset = computed(() =>
  datasets.value.find((d) => d.model_code === olap.modelCode) || datasets.value[0] || null
);

const currentDimensions = computed<any[]>(() => currentDataset.value?.dimensions || []);
const currentMetrics = computed<any[]>(() => currentDataset.value?.metrics || []);

const dimNameMap = computed<Record<string, string>>(() => {
  const m: Record<string, string> = {};
  for (const d of currentDimensions.value) m[d.dim_code] = d.dim_name || d.dim_code;
  return m;
});

const metricNameMap = computed<Record<string, string>>(() => {
  const m: Record<string, string> = {};
  for (const mt of currentMetrics.value) m[mt.metric_code] = mt.metric_name || mt.metric_code;
  return m;
});

const rawResultKeys = computed(() => (queryRows.value.length ? Object.keys(queryRows.value[0]) : []));

// Table Calculations (Rank / Running Total / Share %)
const computedDetailRows = computed(() => {
  if (!queryRows.value.length || tableCalcMode.value === 'none' || !activeVisualMetric.value) {
    return queryRows.value;
  }
  const mKey = activeVisualMetric.value;
  const total = queryRows.value.reduce((s, r) => s + Number(r[mKey] || 0), 0);
  const sortedVals = [...queryRows.value].map((r) => Number(r[mKey] || 0)).sort((a, b) => b - a);
  let running = 0;
  return queryRows.value.map((r) => {
    const v = Number(r[mKey] || 0);
    running += v;
    if (tableCalcMode.value === 'rank') {
      return { ...r, _calc_rank: sortedVals.indexOf(v) + 1 };
    }
    if (tableCalcMode.value === 'running') {
      return { ...r, _calc_running: Math.round(running * 100) / 100 };
    }
    return { ...r, _calc_share: total === 0 ? '0.0' : ((v / total) * 100).toFixed(1) };
  });
});

const detailTableKeys = computed(() => {
  const base = rawResultKeys.value;
  if (tableCalcMode.value === 'rank') return [...base, '_calc_rank'];
  if (tableCalcMode.value === 'running') return [...base, '_calc_running'];
  if (tableCalcMode.value === 'share') return [...base, '_calc_share'];
  return base;
});

function detailColTitle(col: string) {
  if (col === '_calc_rank') return '排名 (Rank)';
  if (col === '_calc_running') return '累计求和';
  if (col === '_calc_share') return '总计占比';
  return metricNameMap.value[col] || dimNameMap.value[col] || col;
}

const sqlColumns = computed(() =>
  sqlRows.value.length ? Object.keys(sqlRows.value[0]).map((k) => ({ title: k, dataIndex: k })) : []
);

const filteredSqlTables = computed(() => {
  const kw = sqlTableKeyword.value.trim().toLowerCase();
  return kw ? sqlTables.value.filter((t) => t.toLowerCase().includes(kw)) : sqlTables.value;
});

// SQL dynamic ${param} parser
const detectedSqlParams = computed(() => {
  const matches = sqlText.value.matchAll(/\$\{([a-zA-Z0-9_]+)\}/g);
  const set = new Set<string>();
  for (const m of matches) {
    set.add(m[1]);
    if (sqlParamValues[m[1]] === undefined) sqlParamValues[m[1]] = '';
  }
  return Array.from(set);
});

// Date Range Picker 双向绑定
const dateRangeModel = computed<string[]>({
  get: () => (olap.startDate && olap.endDate ? [olap.startDate, olap.endDate] : []),
  set: (val: string[]) => {
    if (Array.isArray(val) && val.length === 2) {
      olap.startDate = val[0] || '';
      olap.endDate = val[1] || '';
    } else {
      olap.startDate = '';
      olap.endDate = '';
    }
    scheduleAutoQuery();
  },
});

// SQL 结果直通多维图表 & 交叉透视引擎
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

const sqlChartBars = computed(() => {
  const dimCol = sqlVizDim.value;
  const numCol = sqlVizNum.value;
  if (!sqlRows.value.length || !numCol) return [];
  const sliced = sqlRows.value.slice(0, 20);
  const maxVal = Math.max(...sliced.map((r) => Math.abs(Number(r[numCol] || 0))), 1);
  return sliced.map((r, i) => {
    const raw = Number(r[numCol] || 0);
    return {
      label: dimCol ? String(r[dimCol] ?? `#${i + 1}`) : `#${i + 1}`,
      raw,
      pct: Math.max(2, Math.round((Math.abs(raw) / maxVal) * 100)),
    };
  });
});

const sqlLineData = computed(() => {
  const items = sqlChartBars.value;
  if (!items.length) return { points: [] as any[], path: '', areaPath: '' };
  const maxVal = Math.max(...items.map((i) => i.raw), 1);
  const minVal = Math.min(...items.map((i) => i.raw), 0);
  const span = Math.max(maxVal - minVal, 1);
  const left = 56;
  const right = 728;
  const top = 26;
  const bottom = 195;
  const stepX = items.length > 1 ? (right - left) / (items.length - 1) : 0;
  const points = items.map((it, idx) => ({
    label: it.label,
    shortLabel: it.label.length > 8 ? it.label.slice(-6) : it.label,
    raw: it.raw,
    x: items.length > 1 ? left + idx * stepX : (left + right) / 2,
    y: bottom - ((it.raw - minVal) / span) * (bottom - top),
  }));
  const path = points.map((p, i) => `${i === 0 ? 'M' : 'L'} ${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' ');
  const areaPath = points.length >= 2
    ? `${path} L ${points[points.length - 1].x.toFixed(1)} 195 L ${points[0].x.toFixed(1)} 195 Z`
    : '';
  return { points, path, areaPath };
});

const sqlDonutData = computed(() => {
  const items = sqlChartBars.value.filter((i) => i.raw > 0).slice(0, 8);
  const total = items.reduce((s, i) => s + i.raw, 0);
  const safeTot = Math.max(total, 1);
  const circumference = 2 * Math.PI * 92;
  let acc = 0;
  const segments = items.map((item, idx) => {
    const frac = item.raw / safeTot;
    const dash = frac * circumference;
    const seg = {
      label: item.label,
      raw: item.raw,
      pct: (frac * 100).toFixed(1),
      color: SERIES_COLORS[idx % SERIES_COLORS.length],
      dash: dash.toFixed(2),
      gap: (circumference - dash).toFixed(2),
      offset: (-acc).toFixed(2),
    };
    acc += dash;
    return seg;
  });
  return { total, segments };
});

const MAX_PIVOT_COLS = 120;

interface ColHeaderCell {
  label: string;
  span: number;
}

function buildNestedColHeaderRows(colTuples: string[][], metricCount: number): ColHeaderCell[][] {
  if (!colTuples.length) return [];
  const depth = colTuples[0].length;
  const rows: ColHeaderCell[][] = [];
  for (let lvl = 0; lvl < depth; lvl++) {
    const row: ColHeaderCell[] = [];
    let i = 0;
    while (i < colTuples.length) {
      const prefix = colTuples[i].slice(0, lvl + 1).join('\u0001');
      let j = i + 1;
      while (j < colTuples.length && colTuples[j].slice(0, lvl + 1).join('\u0001') === prefix) {
        j++;
      }
      row.push({ label: colTuples[i][lvl], span: (j - i) * metricCount });
      i = j;
    }
    rows.push(row);
  }
  return rows;
}

function sortColTuples(tuples: string[][]): string[][] {
  return [...tuples].sort((a, b) => {
    for (let i = 0; i < Math.min(a.length, b.length); i++) {
      const cmp = a[i].localeCompare(b[i], 'zh-CN');
      if (cmp !== 0) return cmp;
    }
    return a.length - b.length;
  });
}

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

const numericColumns = computed(() => {
  if (!queryRows.value.length) return [];
  const sample = queryRows.value[0];
  return Object.keys(sample).filter((k) => typeof sample[k] === 'number' && !k.endsWith('_growth_rate'));
});

watch(numericColumns, (cols) => {
  if (cols.length && !cols.includes(activeVisualMetric.value)) {
    activeVisualMetric.value = cols[0];
  }
  const kept = pivotSelectedMetrics.value.filter((m) => cols.includes(m));
  if (!kept.length && cols.length) {
    pivotSelectedMetrics.value = cols.slice(0, 2);
  } else if (kept.length !== pivotSelectedMetrics.value.length) {
    pivotSelectedMetrics.value = kept;
  }
});

function togglePivotGroup(groupKey: string) {
  collapsedPivotGroups[groupKey] = !collapsedPivotGroups[groupKey];
}

const summaryKpis = computed(() => {
  if (!queryRows.value.length) return [];
  return olap.metrics
    .filter((m) => numericColumns.value.includes(m))
    .slice(0, 4)
    .map((m) => {
      const vals = queryRows.value.map((r) => Number(r[m] || 0));
      const sum = vals.reduce((a, b) => a + b, 0);
      return { key: m, label: metricNameMap.value[m] || m, sum, avg: sum / Math.max(vals.length, 1), max: Math.max(...vals, 0) };
    });
});

const pivotData = computed(() => {
  if (!queryRows.value.length || !numericColumns.value.length) return null;
  let rDims = [...olap.rowDims];
  let cDims = [...olap.colDims];
  if (!cDims.length && rDims.length >= 2) {
    cDims = [rDims[rDims.length - 1]];
    rDims = rDims.slice(0, -1);
  }
  if (!rDims.length || !cDims.length) return null;

  const metrics = pivotSelectedMetrics.value.length
    ? pivotSelectedMetrics.value.filter((m) => numericColumns.value.includes(m))
    : [numericColumns.value[0]];
  if (!metrics.length) return null;

  const hasMultiRowDims = rDims.length > 1;
  const colTupleMap = new Map<string, string[]>();
  const colTotals: Record<string, Record<string, number>> = {};
  const grandTotals: Record<string, number> = {};
  const maxByMetric: Record<string, number> = {};
  metrics.forEach((m) => { grandTotals[m] = 0; maxByMetric[m] = 1; });

  const groupMap = new Map<string, {
    key: string;
    totals: Record<string, Record<string, number>>;
    rowTotals: Record<string, number>;
    childMap: Map<string, {
      rk: string;
      subLabel: string;
      tuple: string[];
      cells: Record<string, Record<string, number>>;
      rowTotals: Record<string, number>;
    }>;
  }>();

  for (const row of queryRows.value) {
    const rTuple = rDims.map((d) => String(row[d] ?? '空'));
    const gKey = rTuple[0];
    const rk = rTuple.join(' / ');
    const subLabel = rTuple.slice(1).join(' / ');
    const cTuple = cDims.map((d) => String(row[d] ?? '空'));
    const ck = cTuple.join(' / ');
    if (!colTupleMap.has(ck)) colTupleMap.set(ck, cTuple);
    if (!colTotals[ck]) colTotals[ck] = {};

    let grp = groupMap.get(gKey);
    if (!grp) {
      grp = { key: gKey, totals: {}, rowTotals: {}, childMap: new Map() };
      groupMap.set(gKey, grp);
    }
    if (!grp.totals[ck]) grp.totals[ck] = {};

    let child = grp.childMap.get(rk);
    if (!child) {
      child = { rk, subLabel, tuple: rTuple, cells: {}, rowTotals: {} };
      grp.childMap.set(rk, child);
    }
    if (!child.cells[ck]) child.cells[ck] = {};

    for (const m of metrics) {
      const val = Number(row[m] ?? 0);
      child.cells[ck][m] = (child.cells[ck][m] || 0) + val;
      child.rowTotals[m] = (child.rowTotals[m] || 0) + val;
      grp.totals[ck][m] = (grp.totals[ck][m] || 0) + val;
      grp.rowTotals[m] = (grp.rowTotals[m] || 0) + val;
      colTotals[ck][m] = (colTotals[ck][m] || 0) + val;
      grandTotals[m] = (grandTotals[m] || 0) + val;
      if (child.cells[ck][m] > maxByMetric[m]) maxByMetric[m] = child.cells[ck][m];
    }
  }

  const allColTuples = sortColTuples(Array.from(colTupleMap.values()));
  const truncatedCols = allColTuples.length > MAX_PIVOT_COLS;
  const colTuples = truncatedCols ? allColTuples.slice(0, MAX_PIVOT_COLS) : allColTuples;
  const colKeys = colTuples.map((t) => t.join(' / '));
  const colHeaderRows = buildNestedColHeaderRows(colTuples, metrics.length);
  const headerRowCount = colHeaderRows.length + (metrics.length > 1 ? 1 : 0);

  const groups = Array.from(groupMap.values()).map((g) => ({
    key: g.key,
    totals: g.totals,
    rowTotals: g.rowTotals,
    children: Array.from(g.childMap.values()),
  }));

  const tabularRows: Array<{
    rk: string;
    tuple: string[];
    firstColSpan: number;
    cells: Record<string, Record<string, number>>;
    rowTotals: Record<string, number>;
  }> = [];
  for (const grp of groups) {
    grp.children.forEach((child, idx) => {
      tabularRows.push({
        rk: child.rk,
        tuple: child.tuple,
        firstColSpan: idx === 0 ? grp.children.length : 0,
        cells: child.cells,
        rowTotals: child.rowTotals,
      });
    });
  }

  return {
    rowLabel: rDims.map((d) => dimNameMap.value[d] || d).join(' / '),
    colLabel: cDims.map((d) => dimNameMap.value[d] || d).join(' / '),
    rowDimNames: rDims.map((d) => dimNameMap.value[d] || d),
    metrics,
    hasMultiRowDims,
    colKeys,
    colHeaderRows,
    headerRowCount,
    truncatedCols,
    totalColCount: allColTuples.length,
    groups,
    tabularRows,
    colTotals,
    grandTotals,
    maxByMetric,
  };
});

function pivotCellStyle(val: number | undefined, maxCell: number) {
  if (!pivotHeatmap.value || !val || val <= 0) return {};
  const ratio = Math.min(1, val / Math.max(maxCell, 1));
  return { background: `rgba(22, 93, 255, ${(0.06 + ratio * 0.28).toFixed(2)})` };
}

const chartSeries = computed(() => {
  if (!queryRows.value.length || !activeVisualMetric.value) return [];
  const metricCol = activeVisualMetric.value;
  const dims = Array.from(new Set([...olap.rowDims, ...olap.colDims]));
  const sliced = queryRows.value.slice(0, 20);
  const maxVal = Math.max(...sliced.map((r) => Math.abs(Number(r[metricCol] || 0))), 1);
  return sliced.map((r, i) => {
    const raw = Number(r[metricCol] || 0);
    const label = dims.length ? dims.map((d) => String(r[d] ?? '')).join(' · ') : `#${i + 1}`;
    return {
      label,
      primaryVal: dims.length ? String(r[dims[0]] ?? '') : '',
      raw,
      pct: Math.max(2, Math.round((Math.abs(raw) / maxVal) * 100)),
    };
  });
});

// Donut Chart Engine
const donutTotal = computed(() => chartSeries.value.reduce((s, i) => s + Math.max(i.raw, 0), 0));

const donutSegments = computed(() => {
  const items = chartSeries.value.filter((i) => i.raw > 0).slice(0, 8);
  const tot = Math.max(items.reduce((s, i) => s + i.raw, 0), 1);
  const circumference = 2 * Math.PI * 92;
  let acc = 0;
  return items.map((item, idx) => {
    const frac = item.raw / tot;
    const dash = frac * circumference;
    const seg = {
      label: item.label,
      raw: item.raw,
      pct: (frac * 100).toFixed(1),
      color: SERIES_COLORS[idx % SERIES_COLORS.length],
      dash: dash.toFixed(2),
      gap: (circumference - dash).toFixed(2),
      offset: (-acc).toFixed(2),
    };
    acc += dash;
    return seg;
  });
});

// Combo Chart Engine (Bar + Secondary Line)
const comboChart = computed(() => {
  const barMetric = activeVisualMetric.value;
  const lineMetric = numericColumns.value.find((m) => m !== barMetric) || '';
  const dims = Array.from(new Set([...olap.rowDims, ...olap.colDims]));
  const sliced = queryRows.value.slice(0, 14);
  if (!sliced.length || !barMetric) {
    return { barMetric, lineMetric, bars: [], linePoints: [], linePath: '' };
  }
  const maxBar = Math.max(...sliced.map((r) => Math.abs(Number(r[barMetric] || 0))), 1);
  const maxLine = lineMetric ? Math.max(...sliced.map((r) => Math.abs(Number(r[lineMetric] || 0))), 1) : 1;
  const left = 64;
  const right = 720;
  const top = 28;
  const bottom = 195;
  const step = sliced.length > 1 ? (right - left) / (sliced.length - 1) : 0;
  const barW = Math.min(34, Math.max(12, Math.floor((right - left) / Math.max(sliced.length * 1.8, 1))));

  const bars = sliced.map((r, i) => {
    const raw = Number(r[barMetric] || 0);
    const label = dims.length ? dims.map((d) => String(r[d] ?? '')).join(' · ') : `#${i + 1}`;
    const h = Math.max(2, (Math.abs(raw) / maxBar) * (bottom - top));
    return {
      label,
      shortLabel: label.length > 8 ? label.slice(-6) : label,
      raw,
      x: sliced.length > 1 ? left + i * step : (left + right) / 2,
      y: bottom - h,
      h,
      w: barW,
    };
  });

  const linePoints = lineMetric
    ? sliced.map((r, i) => {
        const raw = Number(r[lineMetric] || 0);
        const label = dims.length ? dims.map((d) => String(r[d] ?? '')).join(' · ') : `#${i + 1}`;
        return {
          label,
          raw,
          x: sliced.length > 1 ? left + i * step : (left + right) / 2,
          y: bottom - (Math.abs(raw) / maxLine) * (bottom - top),
        };
      })
    : [];

  const linePath = linePoints.map((p, i) => `${i === 0 ? 'M' : 'L'} ${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' ');
  return { barMetric, lineMetric, bars, linePoints, linePath };
});

// Multi-series Line Chart Engine
const multiSeriesChart = computed(() => {
  if (!queryRows.value.length || !activeVisualMetric.value) {
    return { xLabels: [] as Array<{ x: number; shortLabel: string }>, series: [] as any[] };
  }
  const metricCol = activeVisualMetric.value;
  const dims = Array.from(new Set([...olap.rowDims, ...olap.colDims]));
  const xDim = dims.find((d) => d.includes('date') || d.includes('time')) || dims[0];
  const sDim = dims.find((d) => d !== xDim);

  const xKeys = Array.from(new Set(queryRows.value.map((r, i) => (xDim ? String(r[xDim] ?? '') : `#${i + 1}`)))).sort();
  const sKeys = sDim
    ? Array.from(new Set(queryRows.value.map((r) => String(r[sDim] ?? '默认')))).slice(0, 6)
    : [metricNameMap.value[metricCol] || metricCol];

  const agg: Record<string, Record<string, number>> = {};
  let maxVal = 1;
  let minVal = Infinity;

  for (const r of queryRows.value) {
    const xk = xDim ? String(r[xDim] ?? '') : '#1';
    const sk = sDim ? String(r[sDim] ?? '默认') : sKeys[0];
    if (!sKeys.includes(sk)) continue;
    if (!agg[sk]) agg[sk] = {};
    agg[sk][xk] = (agg[sk][xk] || 0) + Number(r[metricCol] || 0);
  }
  for (const sk of sKeys) {
    for (const xk of xKeys) {
      const v = agg[sk]?.[xk] ?? 0;
      if (v > maxVal) maxVal = v;
      if (v < minVal) minVal = v;
    }
  }
  if (!Number.isFinite(minVal)) minVal = 0;
  const baseMin = Math.min(minVal, 0);
  const span = Math.max(maxVal - baseMin, 1);

  const left = 56;
  const right = 728;
  const top = 26;
  const bottom = 195;
  const stepX = xKeys.length > 1 ? (right - left) / (xKeys.length - 1) : 0;

  const xLabels = xKeys.map((xk, idx) => ({
    x: xKeys.length > 1 ? left + idx * stepX : (left + right) / 2,
    shortLabel: xk.length > 10 ? xk.slice(-5) : xk,
  }));

  const series = sKeys.map((sk, sIdx) => {
    const color = SERIES_COLORS[sIdx % SERIES_COLORS.length];
    const points = xKeys.map((xk, idx) => {
      const raw = agg[sk]?.[xk] ?? 0;
      return {
        xLabel: xk,
        raw,
        x: xKeys.length > 1 ? left + idx * stepX : (left + right) / 2,
        y: bottom - ((raw - baseMin) / span) * (bottom - top),
      };
    });
    const path = points.map((p, i) => `${i === 0 ? 'M' : 'L'} ${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' ');
    const areaPath = points.length >= 2
      ? `${path} L ${points[points.length - 1].x.toFixed(1)} 195 L ${points[0].x.toFixed(1)} 195 Z`
      : '';
    return { name: sk, color, points, path, areaPath };
  });

  return { xLabels, series };
});

function formatNum(v: any): string {
  if (v === undefined || v === null || Number.isNaN(Number(v))) return '-';
  const num = Number(v);
  return Number.isInteger(num) ? num.toLocaleString() : num.toLocaleString(undefined, { maximumFractionDigits: 2 });
}

// Export Chart PNG (2x HiDPI)
function exportChartPng() {
  const svgEl = activeChartSvg.value;
  if (!svgEl) {
    Message.info('请先切换至「多系列折线 / 环形占比 / 柱折组合」视图导出高清 PNG');
    return;
  }
  const serializer = new XMLSerializer();
  const svgStr = serializer.serializeToString(svgEl);
  const blob = new Blob([svgStr], { type: 'image/svg+xml;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const img = new Image();
  img.onload = () => {
    const w = svgEl.viewBox.baseVal.width || 760;
    const h = svgEl.viewBox.baseVal.height || 260;
    const canvas = document.createElement('canvas');
    canvas.width = w * 2;
    canvas.height = h * 2;
    const ctx = canvas.getContext('2d');
    if (ctx) {
      ctx.fillStyle = '#ffffff';
      ctx.fillRect(0, 0, canvas.width, canvas.height);
      ctx.scale(2, 2);
      ctx.drawImage(img, 0, 0, w, h);
      const a = document.createElement('a');
      a.href = canvas.toDataURL('image/png');
      a.download = `${olap.modelCode}_${chartKind.value}.png`;
      a.click();
      Message.success('已导出高清图表 PNG');
    }
    URL.revokeObjectURL(url);
  };
  img.src = url;
}

// Share Analysis Link (URL Hash State Serialization)
async function shareAnalysisLink() {
  try {
    const state = {
      modelCode: olap.modelCode,
      rowDims: olap.rowDims,
      colDims: olap.colDims,
      metrics: olap.metrics,
      filters: olap.filters.map((f) => ({ dim: f.dim, value: f.value })),
      having: olap.having.filter((h) => h.metric && h.value !== undefined),
      startDate: olap.startDate,
      endDate: olap.endDate,
      timeGranularity: olap.timeGranularity,
      compareType: olap.compareType,
      orderBy: olap.orderBy,
      orderDir: olap.orderDir,
      limit: olap.limit,
      resultTab: resultTab.value,
      chartKind: chartKind.value,
    };
    const encoded = btoa(unescape(encodeURIComponent(JSON.stringify(state))));
    const shareUrl = `${window.location.origin}${window.location.pathname}#/adhoc?q=${encoded}`;
    window.history.replaceState(null, '', `#/adhoc?q=${encoded}`);
    await navigator.clipboard.writeText(shareUrl);
    Message.success('已复制分析分享链接，打开即可还原当前多维视图');
  } catch (e: any) {
    Message.error(e.message || '生成分享链接失败');
  }
}

function tryRestoreFromHash(): boolean {
  const match = window.location.hash.match(/[?&]q=([^&]+)/);
  if (!match) return false;
  try {
    const state = JSON.parse(decodeURIComponent(escape(atob(match[1]))));
    if (!state.modelCode) return false;
    olap.modelCode = state.modelCode;
    olap.rowDims = state.rowDims || [];
    olap.colDims = state.colDims || [];
    olap.metrics = state.metrics || [];
    olap.filters = (state.filters || []).map((f: any) => ({
      dim: f.dim,
      value: f.value || '',
      values: f.value ? String(f.value).split(',').map((s) => s.trim()).filter(Boolean) : [],
    }));
    olap.having = (state.having || []).map((h: any) => ({ metric: h.metric, op: h.op || '>', value: Number(h.value) }));
    olap.startDate = state.startDate || '';
    olap.endDate = state.endDate || '';
    olap.timeGranularity = state.timeGranularity || '';
    olap.compareType = state.compareType || '';
    olap.orderBy = state.orderBy || '';
    olap.orderDir = state.orderDir || 'DESC';
    olap.limit = state.limit || 500;
    if (state.resultTab) resultTab.value = state.resultTab;
    if (state.chartKind) chartKind.value = state.chartKind;
    return true;
  } catch {
    return false;
  }
}

function toggleRowDim(code: string) {
  const idx = olap.rowDims.indexOf(code);
  if (idx >= 0) olap.rowDims.splice(idx, 1);
  else {
    olap.colDims = olap.colDims.filter((c) => c !== code);
    olap.rowDims.push(code);
  }
  scheduleAutoQuery();
}

function toggleColDim(code: string) {
  const idx = olap.colDims.indexOf(code);
  if (idx >= 0) olap.colDims.splice(idx, 1);
  else {
    olap.rowDims = olap.rowDims.filter((r) => r !== code);
    olap.colDims.push(code);
  }
  scheduleAutoQuery();
}

function swapRowsAndCols() {
  const tmp = [...olap.rowDims];
  olap.rowDims = [...olap.colDims];
  olap.colDims = tmp;
  scheduleAutoQuery();
}

function toggleMetric(code: string) {
  const idx = olap.metrics.indexOf(code);
  if (idx >= 0) {
    if (olap.metrics.length === 1) {
      Message.warning('至少保留一个度量指标');
      return;
    }
    olap.metrics.splice(idx, 1);
  } else {
    olap.metrics.push(code);
  }
  scheduleAutoQuery();
}

async function ensureDimCandidates(dimCode: string) {
  if (!dimCode || dimCandidates[dimCode]?.length) return;
  const firstMetric = olap.metrics[0] || currentMetrics.value[0]?.metric_code;
  if (!firstMetric) return;
  try {
    const res = await dmpApi.queryMetrics({
      modelCode: olap.modelCode,
      metrics: [firstMetric],
      dimensions: [dimCode],
      limit: 50,
      useCache: true,
    });
    dimCandidates[dimCode] = Array.from(
      new Set((res.rows || []).map((r: any) => String(r[dimCode] ?? '')).filter(Boolean))
    );
  } catch {
    dimCandidates[dimCode] = [];
  }
}

function addFilterForDim(dimCode: string) {
  olap.filters.push({ dim: dimCode, value: '', values: [] });
  ensureDimCandidates(dimCode);
}

function syncFilterValue(flt: UiFilterItem) {
  flt.value = (flt.values || []).join(',');
  scheduleAutoQuery();
}

function removeFilter(idx: number) {
  olap.filters.splice(idx, 1);
  scheduleAutoQuery();
}

function addHavingFilter() {
  olap.having.push({ metric: olap.metrics[0] || '', op: '>', value: 0 });
}

function removeHaving(idx: number) {
  olap.having.splice(idx, 1);
  scheduleAutoQuery();
}

function applyDatePreset(preset: '7d' | '30d' | 'nov' | 'all') {
  if (preset === 'all') {
    olap.startDate = '';
    olap.endDate = '';
  } else if (preset === 'nov') {
    olap.startDate = '2026-11-01';
    olap.endDate = '2026-11-30';
  } else {
    const end = new Date('2026-11-30');
    const start = new Date(end);
    start.setDate(end.getDate() - (preset === '7d' ? 6 : 29));
    olap.startDate = start.toISOString().slice(0, 10);
    olap.endDate = end.toISOString().slice(0, 10);
  }
  scheduleAutoQuery();
}

function drillIntoValue(rawVal: string) {
  if (!rawVal || !olap.rowDims.length) return;
  const currentDim = olap.rowDims[0];
  const val = rawVal.split(' / ')[0];
  const unusedDim = currentDimensions.value.find(
    (d) => !olap.rowDims.includes(d.dim_code) && !olap.colDims.includes(d.dim_code)
  );
  if (!unusedDim) {
    Message.info('当前模型已无更多可下钻的剩余维度');
    return;
  }
  drillStack.value.push({ dim: currentDim, val, prevRowDims: [...olap.rowDims] });
  const existing = olap.filters.find((f) => f.dim === currentDim);
  if (existing) {
    existing.values = [val];
    existing.value = val;
  } else {
    olap.filters.push({ dim: currentDim, value: val, values: [val] });
  }
  olap.rowDims = [unusedDim.dim_code];
  runOlapQuery();
}

function drillBack() {
  const last = drillStack.value.pop();
  if (!last) return;
  olap.filters = olap.filters.filter((f) => !(f.dim === last.dim && f.value === last.val));
  olap.rowDims = last.prevRowDims;
  runOlapQuery();
}

function onModelChange() {
  const ds = currentDataset.value;
  if (!ds) return;
  const dims = (ds.dimensions || []).map((d: any) => d.dim_code);
  const mts = (ds.metrics || []).map((m: any) => m.metric_code);
  olap.rowDims = dims.slice(0, 1);
  olap.colDims = dims.length > 1 ? [dims[1]] : [];
  olap.metrics = mts.slice(0, 2);
  olap.filters = [];
  olap.having = [];
  drillStack.value = [];
  runOlapQuery();
}

function resetOlap() {
  onModelChange();
}

watch(
  () => [olap.timeGranularity, olap.compareType, olap.orderBy, olap.orderDir, olap.limit, simRole.value, simRegion.value],
  () => scheduleAutoQuery()
);

async function runOlapQuery() {
  if (!olap.modelCode || !olap.metrics.length) {
    Message.warning('请先选择数据模型和至少一个指标');
    return;
  }
  loading.value = true;
  try {
    const headers: Record<string, string> = {};
    if (simRole.value) headers['X-User-Role'] = encodeURIComponent(simRole.value);
    if (simRole.value === 'regional_manager' && simRegion.value) {
      headers['X-User-Region'] = encodeURIComponent(simRegion.value);
    }
    const payload = buildMetricQueryPayload({
      ...olap,
      having: olap.having.filter((h) => h.metric && h.value !== undefined) as any,
    });
    const res = await dmpApi.queryMetrics(payload, headers);
    queryRows.value = res.rows || [];
    queryMeta.value = res.meta;
    if (!pivotData.value && resultTab.value === 'pivot') {
      resultTab.value = 'table';
    }
  } catch (e: any) {
    Message.error(e.message || '多维查询失败');
  } finally {
    loading.value = false;
  }
}

// SQL Mode helpers
function loadSqlHistory(): SqlHistoryItem[] {
  try {
    const raw = localStorage.getItem(SQL_HISTORY_KEY);
    return raw ? JSON.parse(raw) : [];
  } catch {
    return [];
  }
}

function pushSqlHistory(item: SqlHistoryItem) {
  sqlHistory.value = [item, ...sqlHistory.value.filter((h) => h.sql !== item.sql)].slice(0, 20);
  localStorage.setItem(SQL_HISTORY_KEY, JSON.stringify(sqlHistory.value));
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
      sqlTableColsMap[tb] = (res.items || []).map((c: any) => ({
        name: String(c.column_name || c.COLUMN_NAME || c.columnName || ''),
        type: String(c.data_type || c.DATA_TYPE || c.dataType || ''),
      })).filter((c) => c.name);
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

function openSaveAppModal() {
  saveForm.name = `${currentDataset.value?.model_name || olap.modelCode} - 多维分析`;
  saveForm.description = `维度：${[...olap.rowDims, ...olap.colDims].map((d) => dimNameMap.value[d] || d).join(' × ')}；指标：${olap.metrics.map((m) => metricNameMap.value[m] || m).join('、')}`;
  saveForm.chartType = pivotData.value ? 'pivot' : chartKind.value === 'line' ? 'line' : 'bar';
  saveModalVisible.value = true;
}

function confirmSaveApp() {
  if (!saveForm.name.trim()) {
    Message.warning('请输入应用名称');
    return;
  }
  const app: SavedDataApp = {
    id: `app_${Date.now()}`,
    name: saveForm.name.trim(),
    description: saveForm.description.trim(),
    chartType: saveForm.chartType,
    modelCode: olap.modelCode,
    rowDims: [...olap.rowDims],
    colDims: [...olap.colDims],
    metrics: [...olap.metrics],
    filters: olap.filters.map((f) => ({ dim: f.dim, value: f.value })),
    having: olap.having.filter((h) => h.metric && h.value !== undefined) as any,
    startDate: olap.startDate,
    endDate: olap.endDate,
    timeGranularity: olap.timeGranularity || '',
    compareType: olap.compareType || '',
    orderBy: olap.orderBy || '',
    orderDir: olap.orderDir || 'DESC',
    limit: olap.limit,
    updatedAt: new Date().toISOString().slice(0, 10),
  };
  saveDataApp(app);
  saveModalVisible.value = false;
  Message.success('已保存至「应用中心」');
}

function downloadCsv(rows: any[], filename: string) {
  if (!rows.length) return;
  const cols = Object.keys(rows[0]);
  const lines = [
    cols.join(','),
    ...rows.map((r) => cols.map((c) => `"${String(r[c] ?? '').replace(/"/g, '""')}"`).join(',')),
  ];
  const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}

async function exportStreamCsv() {
  if (!olap.modelCode || !olap.metrics.length) return;
  exportingStream.value = true;
  try {
    const headers: Record<string, string> = { 'Content-Type': 'application/json' };
    if (simRole.value) headers['X-User-Role'] = encodeURIComponent(simRole.value);
    if (simRole.value === 'regional_manager' && simRegion.value) headers['X-User-Region'] = encodeURIComponent(simRegion.value);
    const resp = await fetch('/api/v1/metrics/query/stream?format=csv', {
      method: 'POST',
      headers,
      body: JSON.stringify(buildMetricQueryPayload({
        ...olap,
        having: olap.having.filter((h) => h.metric && h.value !== undefined) as any,
      })),
    });
    if (!resp.ok) throw new Error(`流式导出失败 (${resp.status})`);
    const blob = await resp.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${olap.modelCode}_stream.csv`;
    a.click();
    URL.revokeObjectURL(url);
    Message.success('已完成后端零堆堆积流式 CSV 导出');
  } catch {
    downloadCsv(queryRows.value, `${olap.modelCode}_olap.csv`);
    Message.info('已降级为当前结果本地 CSV 导出');
  } finally {
    exportingStream.value = false;
  }
}

function exportSqlCsv() {
  downloadCsv(sqlRows.value, `${sqlDsCode.value}_sql.csv`);
}

function exportPivotCsv() {
  const pd = pivotData.value;
  if (!pd) return;
  const esc = (v: any) => `"${String(v ?? '').replace(/"/g, '""')}"`;
  const colHeaders: string[] = [];
  for (const ck of pd.colKeys) {
    for (const m of pd.metrics) {
      colHeaders.push(esc(pd.metrics.length > 1 ? `${ck} · ${metricNameMap.value[m] || m}` : ck));
    }
  }
  for (const m of pd.metrics) {
    colHeaders.push(esc(pd.metrics.length > 1 ? `行汇总 · ${metricNameMap.value[m] || m}` : '行汇总'));
  }
  const header = [esc(`${pd.rowLabel} \\ ${pd.colLabel}`), ...colHeaders].join(',');
  const body: string[] = [];
  for (const grp of pd.groups) {
    for (const child of grp.children) {
      const cells: string[] = [];
      for (const ck of pd.colKeys) {
        for (const m of pd.metrics) cells.push(esc(child.cells[ck]?.[m] ?? 0));
      }
      for (const m of pd.metrics) cells.push(esc(child.rowTotals[m] ?? 0));
      body.push([esc(child.rk), ...cells].join(','));
    }
  }
  const footerCells: string[] = [];
  for (const ck of pd.colKeys) {
    for (const m of pd.metrics) footerCells.push(esc(pd.colTotals[ck]?.[m] ?? 0));
  }
  for (const m of pd.metrics) footerCells.push(esc(pd.grandTotals[m] ?? 0));
  const footer = [esc('列汇总'), ...footerCells].join(',');

  const csv = '\uFEFF' + [header, ...body, footer].join('\n');
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `${olap.modelCode}_pivot_multi.csv`;
  a.click();
  URL.revokeObjectURL(url);
  Message.success('已原样导出多指标二维交叉透视表（含行列汇总与总计）');
}

async function copyCompiledSql() {
  if (!queryMeta.value?.compiledSql) return;
  await navigator.clipboard.writeText(queryMeta.value.compiledSql);
  Message.success('已复制编译 SQL');
}

function applyInitialApp(app: SavedDataApp) {
  mode.value = 'olap';
  olap.modelCode = app.modelCode;
  olap.rowDims = [...app.rowDims];
  olap.colDims = [...app.colDims];
  olap.metrics = [...app.metrics];
  olap.filters = (app.filters || []).map((f) => ({
    dim: f.dim,
    value: f.value,
    values: f.value ? f.value.split(',').map((s) => s.trim()).filter(Boolean) : [],
  }));
  olap.having = (app.having || []).map((h) => ({ metric: h.metric, op: h.op, value: Number(h.value) }));
  olap.startDate = app.startDate || '';
  olap.endDate = app.endDate || '';
  olap.timeGranularity = app.timeGranularity || '';
  olap.compareType = app.compareType || '';
  olap.orderBy = app.orderBy || '';
  olap.orderDir = app.orderDir || 'DESC';
  olap.limit = app.limit || 500;
  if (app.chartType === 'line') {
    resultTab.value = 'chart';
    chartKind.value = 'line';
  } else if (app.chartType === 'bar') {
    resultTab.value = 'chart';
    chartKind.value = 'bar';
  } else if (app.chartType === 'table') {
    resultTab.value = 'table';
  } else {
    resultTab.value = 'pivot';
  }
}

watch(
  () => props.initialApp,
  (app) => {
    if (app) {
      applyInitialApp(app);
      runOlapQuery();
    }
  }
);

onMounted(async () => {
  try {
    const [dsRes, srcRes] = await Promise.all([dmpApi.listDatasets(), dmpApi.listDatasources()]);
    datasets.value = dsRes.items || [];
    datasources.value = srcRes.items || [];
    if (datasources.value.length && !datasources.value.some((d) => d.code === sqlDsCode.value)) {
      sqlDsCode.value = datasources.value[0].code;
    }
    const restored = props.allowHashRestore !== false ? tryRestoreFromHash() : false;
    if (!restored && props.initialApp) {
      applyInitialApp(props.initialApp);
    } else if (!restored && datasets.value.length && !datasets.value.some((d) => d.model_code === olap.modelCode)) {
      olap.modelCode = datasets.value[0].model_code;
    }
    await Promise.all([runOlapQuery(), loadSqlSchemaTables()]);
  } catch (e: any) {
    Message.error(e.message || '加载语义模型目录失败');
  }
});
</script>

<style scoped>
.adhoc-top-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 14px;
  margin-bottom: 10px;
  flex-wrap: wrap;
  gap: 8px;
}
.olap-layout,
.sql-layout {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}
.olap-sidebar,
.sql-sidebar {
  width: 226px;
  flex-shrink: 0;
  padding: 12px;
}
.drag-hint {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  opacity: 0.75;
  margin-bottom: 10px;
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
.sidebar-count {
  font-size: 11px;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--dmp-surface-subtle);
}
.field-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.field-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 6px 8px;
  border-radius: 7px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  font-size: 12.5px;
}
.field-item.draggable {
  cursor: grab;
}
.field-item.draggable:active {
  cursor: grabbing;
}
.field-item.clickable {
  cursor: pointer;
}
.field-item.active {
  border-color: rgba(22, 93, 255, 0.45);
  background: rgba(22, 93, 255, 0.06);
}
.field-item-main {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.field-name {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.field-badge {
  font-size: 10px;
  font-weight: 600;
  padding: 1px 4px;
  border-radius: 4px;
  flex-shrink: 0;
}
.field-badge.dim {
  background: rgba(22, 93, 255, 0.12);
  color: #165dff;
}
.field-badge.metric {
  background: rgba(0, 180, 42, 0.12);
  color: #00b42a;
}
.metric-unit {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  flex-shrink: 0;
}
.field-actions {
  display: flex;
  gap: 3px;
  flex-shrink: 0;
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
.mini-chip-btn.on {
  background: #165dff;
  border-color: #165dff;
  color: #fff;
}
.mini-chip-btn.col-btn.on {
  background: #722ed1;
  border-color: #722ed1;
  color: #fff;
}
.olap-main,
.sql-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.shelf-card {
  padding: 10px 12px;
}
.shelf-grid-3 {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}
.shelf-box {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 7px 9px;
  border-radius: 7px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
  min-height: 54px;
  transition: background 0.15s ease, outline 0.15s ease;
}
.shelf-box-title {
  font-size: 11px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
}
.drop-zone.drop-over {
  background: rgba(22, 93, 255, 0.08);
  outline: 1.5px dashed #165dff;
}
.draggable-pill {
  cursor: grab;
}
.shelf-pills {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
}
.shelf-placeholder {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  opacity: 0.65;
}
.shelf-filters-inline {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed var(--dmp-border);
}
.filter-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 6px;
  border-radius: 6px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
}
.filter-eq {
  font-size: 11px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
}
.drill-bar,
.sql-params-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin: 6px 0 0;
  padding: 5px 10px;
  border-radius: 6px;
  background: rgba(22, 93, 255, 0.06);
}
.olap-controls {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--dmp-border);
}
.ctrl-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.ctrl-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.result-card {
  padding: 12px 16px;
  min-height: 520px;
}
.result-summary-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 6px 10px;
  margin-bottom: 10px;
  border-radius: 7px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
}
.rs-kpis {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
}
.rs-kpi-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 5px;
  font-size: 12px;
}
.rs-kpi-name {
  color: var(--dmp-text-secondary);
}
.rs-kpi-val {
  font-size: 14px;
  font-weight: 700;
  color: var(--dmp-text);
  font-variant-numeric: tabular-nums;
}
.pivot-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
  flex-wrap: wrap;
  gap: 8px;
}
.pivot-table-scroll {
  overflow-x: auto;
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
  color: var(--dmp-text);
}
.pivot-corner,
.pivot-row-head {
  text-align: left !important;
  font-weight: 600;
  background: var(--dmp-surface-subtle);
}
.drill-link {
  cursor: pointer;
  color: #165dff;
}
.drill-link:hover {
  text-decoration: underline;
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
  background: rgba(22, 93, 255, 0.09);
}
.mini-bar-chart {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 6px 2px;
}
.mini-bar-row {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 12px;
}
.clickable-bar {
  cursor: pointer;
}
.clickable-bar:hover .mini-bar-label {
  color: #165dff;
}
.mini-bar-label {
  width: 180px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--dmp-text-secondary);
}
.mini-bar-track {
  flex: 1;
  height: 16px;
  border-radius: 6px;
  background: var(--dmp-surface-subtle);
  overflow: hidden;
}
.mini-bar-fill {
  height: 100%;
  border-radius: 6px;
  background: linear-gradient(90deg, #165dff, #0fc6c2);
}
.mini-bar-val {
  width: 96px;
  text-align: right;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.chart-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  margin-bottom: 6px;
  font-size: 12px;
}
.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.legend-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  flex-shrink: 0;
}
.svg-line-wrap {
  width: 100%;
  padding: 6px 0;
}
.line-svg {
  width: 100%;
  height: 245px;
  display: block;
}
.donut-layout {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 32px;
  padding: 12px 0;
  flex-wrap: wrap;
}
.donut-svg {
  width: 240px;
  height: 240px;
}
.donut-legend {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 260px;
}
.donut-legend-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
}
.dl-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dl-pct {
  width: 48px;
  text-align: right;
  font-weight: 600;
  color: #165dff;
}
.dl-val {
  width: 84px;
  text-align: right;
  color: var(--dmp-text-secondary);
  font-variant-numeric: tabular-nums;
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
</style>
