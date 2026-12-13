<template>
  <div class="adhoc-page">
    <!-- 模式 A：已发布只读查询报表顶部栏（极简消费态，隐藏建模与调试工具） -->
    <div v-if="isReadOnlyReport" class="dmp-card report-viewer-header">
      <div class="rv-title-area">
        <div class="rv-title-row">
          <span class="rv-title">{{ reportMeta.name || '查询报表' }}</span>
          <a-tag size="small" color="green" bordered>已发布只读报表</a-tag>
          <a-tag size="small" color="arcoblue" bordered>按当前登录权限自动隔离 (RLS/CLS)</a-tag>
        </div>
        <div v-if="reportMeta.description" class="rv-desc">{{ reportMeta.description }}</div>
      </div>
      <a-space size="small" wrap>
        <a-button size="small" @click="forkPublishedReport">另存为我的分析副本</a-button>
        <a-button
          v-if="publishOptions.allowExport"
          size="small"
          type="outline"
          :loading="exportingStream"
          @click="exportStreamCsv"
        >
          导出 CSV
        </a-button>
        <a-button type="primary" size="small" :loading="loading" @click="runOlapQuery">
          <template #icon><icon-play-arrow /></template>
          刷新数据
        </a-button>
      </a-space>
    </div>

    <!-- 模式 A：已发布报表暴露的业务筛选栏 -->
    <div v-if="isReadOnlyReport" class="dmp-card report-viewer-filters">
      <a-space wrap size="small">
        <span class="ctrl-item">
          <span class="ctrl-label">日期范围</span>
          <a-range-picker
            v-model="viewerDateRange"
            size="small"
            allow-clear
            style="width: 230px"
            value-format="YYYY-MM-DD"
            :placeholder="['开始日期', '结束日期']"
          />
          <a-dropdown trigger="click">
            <a-button size="small">{{ viewerDatePresetLabel || '快捷时间 ▾' }}</a-button>
            <template #content>
              <a-doption @click="applyDatePreset('LAST_7D')">近 7 天</a-doption>
              <a-doption @click="applyDatePreset('LAST_30D')">近 30 天</a-doption>
              <a-doption @click="applyDatePreset('MTD')">本月至今</a-doption>
              <a-doption @click="applyDatePreset('QTD')">本季至今</a-doption>
              <a-doption @click="applyDatePreset('YTD')">本年至今</a-doption>
              <a-doption @click="applyDatePreset('nov')">2026 年 11 月</a-doption>
              <a-doption @click="applyDatePreset('all')">不限时间</a-doption>
            </template>
          </a-dropdown>
        </span>

        <span
          v-for="dimCode in publishOptions.exposedFilters"
          :key="'vf_' + dimCode"
          class="ctrl-item"
        >
          <span class="ctrl-label">{{ dimNameMap[dimCode] || dimCode }}</span>
          <a-select
            :model-value="getViewerFilterValues(dimCode)"
            size="small"
            multiple
            allow-clear
            allow-search
            :filter-option="false"
            :max-tag-count="2"
            style="min-width: 148px; max-width: 240px"
            :placeholder="`全部${dimNameMap[dimCode] || dimCode}`"
            @focus="ensureDimCandidates(dimCode)"
            @search="(kw: string) => onDimCandidateSearch(dimCode, kw)"
            @update:model-value="(vals: any) => setViewerFilterValues(dimCode, vals as string[])"
          >
            <a-option v-for="v in (dimCandidates[dimCode] || [])" :key="v" :value="v">{{ v }}</a-option>
          </a-select>
        </span>
      </a-space>
    </div>

    <!-- 模式 B：编辑态顶部主控栏（3 层瘦身，按钮数量减半） -->
    <div v-else class="dmp-card adhoc-top-bar">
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
          <a-button-group size="small">
            <a-tooltip content="撤销上一步配置 (Cmd/Ctrl + Z)">
              <a-button :disabled="undoStack.length <= 1" @click="undoOlap">↶</a-button>
            </a-tooltip>
            <a-tooltip content="重做 (Cmd/Ctrl + Shift + Z)">
              <a-button :disabled="!redoStack.length" @click="redoOlap">↷</a-button>
            </a-tooltip>
          </a-button-group>
          <a-tag v-if="forkNotice" size="small" color="arcoblue" bordered closable @close="forkNotice = ''">
            {{ forkNotice }}
          </a-tag>
        </template>
      </a-space>

      <a-space v-if="mode === 'olap'" size="small" wrap>
        <a-dropdown trigger="click">
          <a-button size="small" status="success">分享 / 发布 ▾</a-button>
          <template #content>
            <a-doption @click="shareForkLink">
              复制编辑态副本链接（独立 Fork，互不影响）
            </a-doption>
            <a-doption @click="openPublishModal">
              发布为只读查询报表（唯一版本 · 权限隔离）
            </a-doption>
          </template>
        </a-dropdown>

        <a-button size="small" @click="openSaveAppModal">保存草稿</a-button>

        <a-badge :count="(simRole ? 1 : 0) + (queryMeta?.warnings?.length ? 1 : 0)" dot>
          <a-button size="small" @click="debugDrawerVisible = true">调试与治理</a-button>
        </a-badge>

        <a-button v-if="loading" size="small" status="danger" @click="cancelActiveQuery">
          中止
        </a-button>
        <a-button type="primary" size="small" :loading="loading" @click="runOlapQuery">
          <template #icon><icon-play-arrow /></template>
          执行分析
        </a-button>
      </a-space>
      <a-space v-else size="small">
        <a-tag size="small" bordered>Cmd/Ctrl + Enter</a-tag>
        <a-button size="small" :disabled="!sqlPanelState.hasRows" @click="sqlPanelRef?.exportSqlCsv()">导出 CSV</a-button>
        <a-button type="primary" size="small" :loading="sqlPanelState.loading" @click="sqlPanelRef?.runAdhocSql()">
          <template #icon><icon-play-arrow /></template>
          执行只读 SQL
        </a-button>
      </a-space>
    </div>

    <!-- 模式一：多维分析 OLAP 工作台 -->
    <div v-if="mode === 'olap'" class="olap-layout">
      <!-- 左侧：语义模型字段树（只读报表模式下隐藏） -->
      <div v-show="!isReadOnlyReport && !sidebarCollapsed" class="dmp-card olap-sidebar">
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

        <a-input
          v-model="fieldSearchKeyword"
          size="small"
          allow-clear
          placeholder="搜索维度 / 指标..."
          style="margin-bottom: 10px"
        />
        <div class="drag-hint">悬停维度快捷点选，或直接拖拽到右侧配置架</div>

        <div class="sidebar-section-label">
          <span>维度字段</span>
          <span class="sidebar-count">{{ filteredDimensions.length }}</span>
        </div>
        <div class="field-list">
          <template v-if="groupedDimensions.hasFolders">
            <div v-for="grp in groupedDimensions.groups" :key="grp.folder" class="dim-folder-group">
              <button
                type="button"
                class="dim-folder-header"
                @click="toggleDimFolder(grp.folder)"
              >
                <span class="dim-folder-caret">{{ collapsedDimFolders[grp.folder] ? '▸' : '▾' }}</span>
                <span class="dim-folder-name">{{ grp.folder }}</span>
                <span class="dim-folder-count">{{ grp.dims.length }}</span>
              </button>
              <div v-show="!collapsedDimFolders[grp.folder]" class="dim-folder-items">
                <div
                  v-for="dim in grp.dims"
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
              </div>
            </div>
          </template>
          <template v-else>
            <div
              v-for="dim in filteredDimensions"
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
          </template>
          <a-empty v-if="!filteredDimensions.length" description="无匹配维度" />
        </div>

        <a-divider style="margin: 12px 0" />

        <div class="sidebar-section-label">
          <span>度量指标</span>
          <span class="sidebar-count">{{ filteredMetrics.length }}</span>
        </div>
        <div class="field-list">
          <a-tooltip
            v-for="mt in filteredMetrics"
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
          <a-empty v-if="!filteredMetrics.length" description="无匹配指标" />
        </div>
      </div>

      <!-- 右侧：配置架组件 + 结果与可视化展示区 + 底部分屏明细穿透 -->
      <div class="olap-main">
        <OlapShelfBar
          v-show="!isReadOnlyReport && !shelfCollapsed"
          :olap="olap"
          :current-dimensions="currentDimensions"
          :dim-name-map="dimNameMap"
          :metric-name-map="metricNameMap"
          :metric-unit-map="metricUnitMap"
          :metric-formats="effectiveMetricFormats"
          :dim-candidates="dimCandidates"
          :drill-stack="drillStack"
          v-model:drag-over-zone="dragOverZone"
          @drag-start="onDragStart"
          @drop-shelf="onDropShelf"
          @drop-pill="onDropPill"
          @toggle-row-dim="toggleRowDim"
          @toggle-col-dim="toggleColDim"
          @toggle-metric="toggleMetric"
          @open-adhoc-metric="openAdHocMetricModal"
          @remove-adhoc-metric="removeAdHocMetric"
          @promote-adhoc-metric="openPromoteAdHocModal"
          @update-metric-format="updateMetricFormat"
          @reset-metric-format="resetMetricFormat"
          @apply-date-preset="applyDatePreset"
          @clear-date-preset="clearDatePreset"
          @add-filter="addFilterForDim"
          @add-having="addHavingFilter"
          @filter-dim-change="onFilterDimChange"
          @filter-op-change="onFilterOpChange"
          @sync-filter-value="syncFilterValue"
          @sync-filter-text="syncFilterTextValue"
          @sync-filter-range="syncFilterRangeValue"
          @remove-filter="removeFilter"
          @remove-having="removeHaving"
          @ensure-candidates="ensureDimCandidates"
          @search-candidates="onDimCandidateSearch"
          @drill-back="drillBack"
          @drill-back-to="drillBackTo"
          @schedule-query="scheduleAutoQuery"
        />

        <!-- 主画布：简洁视图标题头 + 独立 KPI 指标带 + 图表/表格渲染区 -->
        <div class="dmp-card result-card">
          <div class="canvas-view-header">
            <div class="canvas-view-heading">
              <span class="canvas-view-dot" />
              <span class="canvas-view-title">{{ currentVizTitle }}</span>
              <span v-if="currentDataset?.model_name" class="canvas-view-model">{{ currentDataset.model_name }}</span>
            </div>

            <div v-if="queryMeta" class="query-meta-quiet">
              <span>{{ queryMeta.rowCount }} 行</span>
              <span class="meta-dot">·</span>
              <span>{{ queryMeta.durationMs }} ms</span>
              <template v-if="!isReadOnlyReport && queryMeta.hitCache">
                <span class="meta-dot">·</span>
                <span class="meta-cache">缓存</span>
              </template>
              <template v-if="!isReadOnlyReport && queryMeta.hitPreAgg">
                <span class="meta-dot">·</span>
                <span class="meta-cache">{{ queryMeta.hitPreAgg }}</span>
              </template>
              <template v-if="!isReadOnlyReport && queryMeta.prunedJoins?.length">
                <span class="meta-dot">·</span>
                <a-tooltip :content="`按需裁剪未使用维表：${queryMeta.prunedJoins.join(', ')}`">
                  <span class="meta-pruned">裁剪 {{ queryMeta.prunedJoins.length }} 维表</span>
                </a-tooltip>
              </template>
              <template v-if="queryMeta.warnings?.length">
                <span class="meta-dot">·</span>
                <a-tooltip :content="queryMeta.warnings.join('；')">
                  <span class="meta-warn" @click="debugDrawerVisible = true">⚠ {{ queryMeta.warnings.length }} 项提示</span>
                </a-tooltip>
              </template>
            </div>
          </div>

          <!-- 1. 增强交叉透视表 -->
          <OlapPivotTable
            v-if="resultTab === 'pivot'"
            :pivot-data="pivotData"
            :model-code="olap.modelCode"
            :metric-name-map="metricNameMap"
            :metric-unit-map="metricUnitMap"
            :metric-formats="effectiveMetricFormats"
            :free-drill-dims="unusedDimensions"
            :order-by="olap.orderBy"
            :order-dir="olap.orderDir"
            :read-only="isReadOnlyReport"
            :allow-export="isReadOnlyReport ? publishOptions.allowExport : true"
            :allow-drillthrough="isReadOnlyReport ? publishOptions.allowDrillthrough : true"
            :scroll-max-height="drillthroughState.visible ? '340px' : '540px'"
            @drill="drillIntoValue"
            @cell-select="onPivotCellSelect"
            @cell-drillthrough="openCellDrillthrough"
            @cell-context-action="onPivotCellContextAction"
            @update-metric-format="updateMetricFormat"
            @reset-metric-format="resetMetricFormat"
            @sort-change="onPivotSortChange"
          />

          <!-- 2. 明细数据表（套用列级独立格式） -->
          <template v-else-if="resultTab === 'table'">
            <div v-if="queryRows.length && !isReadOnlyReport" class="pivot-toolbar">
              <a-space size="small">
                <span style="font-size: 12.5px; color: var(--dmp-text-secondary)">快速表计算：</span>
                <a-radio-group v-model="tableCalcMode" type="button" size="small">
                  <a-radio value="none">关闭</a-radio>
                  <a-radio value="rank">排名 Rank</a-radio>
                  <a-radio value="running">累计求和</a-radio>
                  <a-radio value="share">总计占比 %</a-radio>
                </a-radio-group>
              </a-space>
              <a-select v-if="tableCalcMode !== 'none'" v-model="activeVisualMetric" size="small" style="width: 168px">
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
              :scroll="{ x: 'max-content', y: drillthroughState.visible ? 320 : 500 }"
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
                      {{ formatMetricByCode(record[col], col) }}
                    </span>
                    <span v-else>{{ record[col] ?? '-' }}</span>
                  </template>
                </a-table-column>
              </template>
            </a-table>
          </template>

          <!-- 3. ECharts 多维图表引擎 -->
          <OlapChartPanel
            v-else
            :rows="detailOnlyRows"
            :row-dims="olap.rowDims"
            :col-dims="olap.colDims"
            :numeric-columns="numericColumns"
            v-model:active-metric="activeVisualMetric"
            v-model:chart-kind="chartKind"
            :model-code="olap.modelCode"
            :dim-name-map="dimNameMap"
            :metric-name-map="metricNameMap"
            @drill="(v) => !isReadOnlyReport && drillIntoValue(v)"
          />

          <!-- 底部分屏单元格明细穿透面板（无遮挡、可拖拽高度、点击其他单元格自动联动刷新） -->
          <div
            v-if="drillthroughState.visible"
            class="drillthrough-split-pane"
            :style="{ height: drillthroughState.maximized ? '540px' : `${drillthroughState.height}px` }"
          >
            <div
              class="dt-resize-handle"
              title="上下拖拽调整明细面板高度"
              @mousedown.prevent="startResizeDrillthrough"
            >
              <span class="dt-resize-grip" />
            </div>

            <div class="dt-header">
              <a-space size="mini" wrap>
                <span class="dt-title">底层明细穿透</span>
                <a-tag v-if="drillthroughState.metricLabel" size="small" color="arcoblue" bordered>
                  {{ drillthroughState.metricLabel }}：{{ formatMetricByCode(drillthroughState.cellValue, drillthroughState.lastPayload?.metric || '') }}
                </a-tag>
                <a-tag v-for="ctx in drillthroughState.contextTags" :key="ctx.label" size="small" color="purple" bordered>
                  {{ ctx.label }} = {{ ctx.value }}
                </a-tag>
                <a-tag v-if="drillthroughState.meta" size="small" color="green" bordered>
                  {{ drillthroughState.meta.rowCount }} 条 · {{ drillthroughState.meta.durationMs }} ms
                </a-tag>
              </a-space>

              <a-space size="small">
                <a-select
                  v-model="drillthroughState.limit"
                  size="small"
                  style="width: 100px"
                  @change="reloadDrillthrough"
                >
                  <a-option :value="50">前 50 行</a-option>
                  <a-option :value="200">前 200 行</a-option>
                  <a-option :value="500">前 500 行</a-option>
                </a-select>
                <a-button v-if="!isReadOnlyReport" size="small" @click="drillthroughState.showSql = !drillthroughState.showSql">
                  {{ drillthroughState.showSql ? '隐藏 SQL' : 'SQL' }}
                </a-button>
                <a-button
                  v-if="!isReadOnlyReport || publishOptions.allowExport"
                  size="small"
                  type="outline"
                  :disabled="!drillthroughState.rows.length"
                  @click="exportDrillthroughCsv"
                >
                  导出 CSV
                </a-button>
                <a-button size="small" @click="drillthroughState.maximized = !drillthroughState.maximized">
                  {{ drillthroughState.maximized ? '还原' : '展开' }}
                </a-button>
                <a-button size="small" type="text" @click="drillthroughState.visible = false">✕</a-button>
              </a-space>
            </div>

            <div class="dt-body">
              <div
                v-if="drillthroughState.showSql && drillthroughState.meta?.compiledSql"
                class="dmp-code-block"
                style="margin-bottom: 8px; max-height: 110px; overflow: auto"
              >
                {{ drillthroughState.meta.compiledSql }}
              </div>
              <a-spin :loading="drillthroughState.loading" style="width: 100%">
                <a-table
                  v-if="drillthroughState.rows.length"
                  :data="drillthroughState.rows"
                  :pagination="{ pageSize: 15, simple: true }"
                  size="small"
                  :bordered="{ wrapper: true, cell: false }"
                  :scroll="{ x: 'max-content', y: Math.max(120, (drillthroughState.maximized ? 540 : drillthroughState.height) - 110) }"
                >
                  <template #columns>
                    <a-table-column
                      v-for="col in drillthroughColumns"
                      :key="col"
                      :title="dimNameMap[col] || metricNameMap[col] || col"
                      :data-index="col"
                    >
                      <template #cell="{ record }">
                        <span v-if="typeof record[col] === 'number'" style="font-variant-numeric: tabular-nums">
                          {{ formatMetricValue(record[col]) }}
                        </span>
                        <span v-else>{{ record[col] ?? '-' }}</span>
                      </template>
                    </a-table-column>
                  </template>
                </a-table>
                <a-empty v-else-if="!drillthroughState.loading" description="当前单元格下无可见明细记录（可能受 RLS 行级权限过滤）" />
              </a-spin>
            </div>
          </div>
        </div>
      </div>

      <!-- 右侧：Quick BI / FineBI 风格可折叠可视化类型竖排图标栏 -->
      <aside class="dmp-card olap-viz-rail" :class="{ collapsed: vizRailCollapsed }" aria-label="可视化类型切换">
        <div class="viz-rail-header">
          <span v-if="!vizRailCollapsed" class="viz-rail-title">可视化</span>
          <a-tooltip position="left" :content="vizRailCollapsed ? '展开可视化面板' : '收起为图标栏'">
            <button
              type="button"
              class="viz-rail-toggle"
              @click="vizRailCollapsed = !vizRailCollapsed"
            >
              <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
                <path v-if="vizRailCollapsed" d="M10 3.5L5.5 8L10 12.5" />
                <path v-else d="M6 3.5L10.5 8L6 12.5" />
              </svg>
            </button>
          </a-tooltip>
        </div>

        <!-- 表格视图分组 -->
        <div class="viz-rail-section">
          <div v-if="!vizRailCollapsed" class="viz-rail-group-label">表格</div>
          <div class="viz-rail-grid">
            <a-tooltip
              v-for="item in VIZ_TABLE_ITEMS"
              :key="item.id"
              position="left"
              :content="item.fullTitle"
            >
              <button
                type="button"
                class="viz-tile"
                :class="{ active: isVizActive(item.tab) }"
                @click="selectVizTab(item.tab)"
              >
                <svg v-if="item.id === 'pivot'" class="viz-tile-icon" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.5">
                  <rect x="2.5" y="2.5" width="15" height="15" rx="2" />
                  <path d="M2.5 7.5h15M7.5 2.5v15" />
                  <path d="M11 11.5h4M11 14.5h2.5" stroke-linecap="round" />
                </svg>
                <svg v-else class="viz-tile-icon" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.5">
                  <rect x="2.5" y="3" width="15" height="14" rx="2" />
                  <path d="M2.5 7.5h15M2.5 12h15" />
                </svg>
                <span v-if="!vizRailCollapsed" class="viz-tile-label">{{ item.label }}</span>
              </button>
            </a-tooltip>
          </div>
        </div>

        <div class="viz-rail-divider" />

        <!-- 图表视图分组（10 种图表全部一触直达） -->
        <div class="viz-rail-section">
          <div v-if="!vizRailCollapsed" class="viz-rail-group-label">图表</div>
          <div class="viz-rail-grid">
            <a-tooltip
              v-for="item in VIZ_CHART_ITEMS"
              :key="item.kind"
              position="left"
              :content="item.fullTitle"
            >
              <button
                type="button"
                class="viz-tile"
                :class="{ active: isVizActive('chart', item.kind) }"
                @click="selectVizTab('chart', item.kind)"
              >
                <!-- 柱状图 -->
                <svg v-if="item.kind === 'bar'" class="viz-tile-icon" viewBox="0 0 20 20" fill="currentColor">
                  <rect x="3" y="10" width="3.4" height="7" rx="0.8" />
                  <rect x="8.3" y="4.5" width="3.4" height="12.5" rx="0.8" />
                  <rect x="13.6" y="7.5" width="3.4" height="9.5" rx="0.8" />
                </svg>
                <!-- 堆叠柱 -->
                <svg v-else-if="item.kind === 'bar_stack'" class="viz-tile-icon" viewBox="0 0 20 20" fill="currentColor">
                  <rect x="3" y="11" width="3.4" height="6" rx="0.6" />
                  <rect x="3" y="7" width="3.4" height="3.2" rx="0.6" opacity="0.42" />
                  <rect x="8.3" y="8" width="3.4" height="9" rx="0.6" />
                  <rect x="8.3" y="3.5" width="3.4" height="3.7" rx="0.6" opacity="0.42" />
                  <rect x="13.6" y="10" width="3.4" height="7" rx="0.6" />
                  <rect x="13.6" y="5.5" width="3.4" height="3.7" rx="0.6" opacity="0.42" />
                </svg>
                <!-- 水平条形图 -->
                <svg v-else-if="item.kind === 'hbar'" class="viz-tile-icon" viewBox="0 0 20 20" fill="currentColor">
                  <rect x="3" y="3.5" width="13" height="3.2" rx="0.8" />
                  <rect x="3" y="8.4" width="9.5" height="3.2" rx="0.8" />
                  <rect x="3" y="13.3" width="11.5" height="3.2" rx="0.8" />
                </svg>
                <!-- 折线图 -->
                <svg v-else-if="item.kind === 'line'" class="viz-tile-icon" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M2.8 14.5L7.4 9.2L11.4 11.8L17.2 5" />
                  <circle cx="7.4" cy="9.2" r="1.3" fill="currentColor" stroke="none" />
                  <circle cx="11.4" cy="11.8" r="1.3" fill="currentColor" stroke="none" />
                  <circle cx="17.2" cy="5" r="1.3" fill="currentColor" stroke="none" />
                </svg>
                <!-- 面积图 -->
                <svg v-else-if="item.kind === 'area'" class="viz-tile-icon" viewBox="0 0 20 20" fill="none">
                  <path d="M2.8 15.5L7.4 9.5L11.6 11.8L17.2 5.5V16.5H2.8Z" fill="currentColor" fill-opacity="0.22" />
                  <path d="M2.8 15.5L7.4 9.5L11.6 11.8L17.2 5.5" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" />
                </svg>
                <!-- 环形图 -->
                <svg v-else-if="item.kind === 'donut'" class="viz-tile-icon" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="2.6">
                  <circle cx="10" cy="10" r="6" stroke-opacity="0.25" />
                  <path d="M10 4a6 6 0 0 1 6 6" stroke-linecap="round" />
                </svg>
                <!-- 双轴组合图 -->
                <svg v-else-if="item.kind === 'combo'" class="viz-tile-icon" viewBox="0 0 20 20" fill="none">
                  <rect x="3" y="11" width="3" height="6" rx="0.6" fill="currentColor" fill-opacity="0.42" />
                  <rect x="8.5" y="8.5" width="3" height="8.5" rx="0.6" fill="currentColor" fill-opacity="0.42" />
                  <rect x="14" y="10" width="3" height="7" rx="0.6" fill="currentColor" fill-opacity="0.42" />
                  <path d="M4.5 8L10 5L15.5 6.5" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" />
                </svg>
                <!-- 散点图 -->
                <svg v-else-if="item.kind === 'scatter'" class="viz-tile-icon" viewBox="0 0 20 20" fill="currentColor">
                  <path d="M3 3.5V17H17" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" opacity="0.45" />
                  <circle cx="7" cy="12.5" r="1.7" />
                  <circle cx="10.5" cy="9" r="1.7" />
                  <circle cx="14.5" cy="6" r="1.7" />
                  <circle cx="13.5" cy="11.5" r="1.4" opacity="0.6" />
                </svg>
                <!-- 漏斗图 -->
                <svg v-else-if="item.kind === 'funnel'" class="viz-tile-icon" viewBox="0 0 20 20" fill="currentColor">
                  <path d="M3 4H17L15 7.2H5L3 4Z" />
                  <path d="M5.4 8.6H14.6L13 11.8H7L5.4 8.6Z" opacity="0.72" />
                  <path d="M7.6 13.2H12.4L11.2 16.4H8.8L7.6 13.2Z" opacity="0.45" />
                </svg>
                <!-- 矩阵热力图 -->
                <svg v-else class="viz-tile-icon" viewBox="0 0 20 20" fill="currentColor">
                  <rect x="3" y="3" width="4" height="4" rx="0.8" opacity="0.3" />
                  <rect x="8" y="3" width="4" height="4" rx="0.8" opacity="0.75" />
                  <rect x="13" y="3" width="4" height="4" rx="0.8" />
                  <rect x="3" y="8" width="4" height="4" rx="0.8" opacity="0.65" />
                  <rect x="8" y="8" width="4" height="4" rx="0.8" />
                  <rect x="13" y="8" width="4" height="4" rx="0.8" opacity="0.45" />
                  <rect x="3" y="13" width="4" height="4" rx="0.8" />
                  <rect x="8" y="13" width="4" height="4" rx="0.8" opacity="0.35" />
                  <rect x="13" y="13" width="4" height="4" rx="0.8" opacity="0.75" />
                </svg>
                <span v-if="!vizRailCollapsed" class="viz-tile-label">{{ item.label }}</span>
              </button>
            </a-tooltip>
          </div>
        </div>
      </aside>
    </div>

    <!-- 模式二：即席 SQL 工作台组件 -->
    <SqlAdhocPanel
      v-else
      ref="sqlPanelRef"
      :datasources="datasources"
      @state-change="(s) => { sqlPanelState.loading = s.loading; sqlPanelState.hasRows = s.hasRows; }"
    />

    <!-- 调试与治理抽屉（集中收纳 RLS/CLS 权限模拟、真汇总/缓存开关、编译 SQL 诊断与工具操作） -->
    <a-drawer
      v-model:visible="debugDrawerVisible"
      title="调试与治理中心"
      :width="460"
      :footer="false"
    >
      <div class="debug-section">
        <div class="debug-section-title">数据权限模拟（RLS 行级过滤 / CLS 列级脱敏）</div>
        <a-space direction="vertical" fill size="small">
          <div class="debug-row">
            <span>当前模拟角色</span>
            <a-select v-model="simRole" size="small" allow-clear placeholder="管理员 (全部可见)" style="width: 210px">
              <a-option value="regional_manager">大区经理 (RLS 区域隔离)</a-option>
              <a-option value="guest">访客 (CLS 敏感列脱敏)</a-option>
            </a-select>
          </div>
          <div v-if="simRole === 'regional_manager'" class="debug-row">
            <span>所属大区</span>
            <a-select v-model="simRegion" size="small" allow-create style="width: 210px">
              <a-option value="华东区">华东区</a-option>
              <a-option value="华北区">华北区</a-option>
              <a-option value="华南区">华南区</a-option>
              <a-option value="西南区">西南区</a-option>
            </a-select>
          </div>
        </a-space>
      </div>

      <a-divider style="margin: 14px 0" />

      <div class="debug-section">
        <div class="debug-section-title">查询引擎与计算策略</div>
        <a-space direction="vertical" fill size="small">
          <div class="debug-row">
            <span>SQL 真汇总 (DuckDB GROUPING SETS)</span>
            <a-switch v-model="pivotTrueTotals" size="small" />
          </div>
          <div class="debug-row">
            <span>启用服务端查询缓存</span>
            <a-switch v-model="olap.useCache" size="small" />
          </div>
          <div class="debug-row">
            <span>配置变更自动触发查询</span>
            <a-switch v-model="autoQuery" size="small" />
          </div>
        </a-space>
      </div>

      <a-divider style="margin: 14px 0" />

      <div class="debug-section">
        <div class="debug-section-title">高级工具操作</div>
        <a-space wrap size="small">
          <a-button size="small" :disabled="!olap.rowDims.length && !olap.colDims.length" @click="swapRowsAndCols">
            行列转置
          </a-button>
          <a-button size="small" :loading="exportingStream" @click="exportStreamCsv">
            流式导出 CSV
          </a-button>
          <a-button size="small" status="danger" @click="resetOlap">
            重置当前分析
          </a-button>
        </a-space>
      </div>

      <a-divider style="margin: 14px 0" />

      <div class="debug-section">
        <div style="display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px">
          <span class="debug-section-title" style="margin-bottom: 0">编译 SQL 诊断</span>
          <a-button size="mini" @click="copyCompiledSql">复制 SQL</a-button>
        </div>
        <a-alert
          v-if="queryMeta?.warnings?.length"
          type="warning"
          style="margin-bottom: 10px"
        >
          <div v-for="(w, wIdx) in queryMeta.warnings" :key="wIdx" style="font-size: 12px; line-height: 1.55">
            {{ w }}
          </div>
        </a-alert>
        <div v-if="queryMeta?.prunedJoins?.length" style="margin-bottom: 10px; font-size: 12px; color: var(--dmp-text-secondary)">
          <span>已自动裁剪未使用维表：</span>
          <a-space size="mini" wrap style="margin-top: 4px">
            <a-tag v-for="pj in queryMeta.prunedJoins" :key="pj" size="small" color="cyan" bordered>{{ pj }}</a-tag>
          </a-space>
        </div>
        <div class="dmp-code-block" style="max-height: 280px; overflow: auto">
          {{ queryMeta?.compiledSql || '-- 点击「执行分析」查看编译后的语义 SQL' }}
        </div>
      </div>
    </a-drawer>

    <!-- 画布临时计算字段弹窗（M6.3） -->
    <a-modal v-model:visible="adHocModalVisible" title="新建画布临时计算字段" ok-text="添加到指标架" @ok="confirmAddAdHocMetric">
      <a-form :model="adHocForm" layout="vertical" size="small">
        <a-form-item label="计算模式">
          <a-radio-group v-model="adHocForm.mode" type="button">
            <a-radio value="expr">派生公式（基于已发布指标）</a-radio>
            <a-radio value="agg">动态聚合切换（SUM/AVG/COUNT_DISTINCT...）</a-radio>
          </a-radio-group>
        </a-form-item>
        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="字段显示名称" required>
              <a-input v-model="adHocForm.label" placeholder="例如：客单价 / 去重用户数" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="字段英文编码" required>
              <a-input v-model="adHocForm.code" placeholder="例如：calc_aov" />
            </a-form-item>
          </a-col>
        </a-row>
        <template v-if="adHocForm.mode === 'expr'">
          <a-form-item label="计算公式（统一使用 {{metric_code}} 引用已发布指标，支持四则运算与 NULLIF/COALESCE/ABS/ROUND）" required>
            <a-textarea
              v-model="adHocForm.expr"
              :auto-size="{ minRows: 2, maxRows: 4 }"
              placeholder="例如：{{pay_amount}} / NULLIF({{paid_order_cnt}}, 0)"
              style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
            />
          </a-form-item>
          <div style="display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 6px">
            <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">点击插入指标符号：</span>
            <a-tag
              v-for="mt in currentMetrics"
              :key="mt.metric_code"
              size="small"
              color="green"
              style="cursor: pointer"
              @click="adHocForm.expr = adHocForm.expr ? `${adHocForm.expr} {{${mt.metric_code}}}` : `{{${mt.metric_code}}}`"
            >
              {{ mt.metric_name }} ({{ mt.metric_code }})
            </a-tag>
          </div>
        </template>
        <template v-else>
          <a-row :gutter="10">
            <a-col :span="12">
              <a-form-item label="聚合方式" required>
                <a-select v-model="adHocForm.aggType">
                  <a-option value="SUM">求和 SUM</a-option>
                  <a-option value="AVG">均值 AVG</a-option>
                  <a-option value="COUNT">计数 COUNT</a-option>
                  <a-option value="COUNT_DISTINCT">去重计数 COUNT DISTINCT</a-option>
                  <a-option value="MAX">最大值 MAX</a-option>
                  <a-option value="MIN">最小值 MIN</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="目标字段" required>
                <a-select v-model="adHocForm.field" allow-create placeholder="选择或输入主表列名">
                  <a-option v-for="d in currentDimensions" :key="d.dim_code" :value="d.dim_code">
                    {{ d.dim_name || d.dim_code }} ({{ d.dim_code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
        </template>
      </a-form>
    </a-modal>

    <!-- 画布计算字段一键沉淀为正式指标弹窗（P1） -->
    <a-modal
      v-model:visible="promoteModalVisible"
      title="沉淀为正式语义指标"
      ok-text="发布并替换画布字段"
      :ok-loading="promoteSaving"
      @ok="confirmPromoteAdHocMetric"
    >
      <a-alert type="info" style="margin-bottom: 12px">
        沉淀后将发布至当前语义模型（<code>{{ olap.modelCode }}</code>）并自动写入指标血缘，所有看板与分析均可直接复用。
      </a-alert>
      <a-form :model="promoteForm" layout="vertical" size="small">
        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="正式指标编码" required>
              <a-input v-model="promoteForm.metricCode" placeholder="如 aov_per_order" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="正式指标名称" required>
              <a-input v-model="promoteForm.metricName" placeholder="如 客单价" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="指标类型" required>
              <a-select v-model="promoteForm.metricType">
                <a-option value="COMPOSITE">COMPOSITE · 复合指标</a-option>
                <a-option value="DERIVED">DERIVED · 派生指标</a-option>
                <a-option value="ATOMIC">ATOMIC · 原子指标</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="显示单位">
              <a-input v-model="promoteForm.unit" placeholder="元 / 笔 / %" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="正式指标公式（支持 {{metric_code}} 符号依赖）" required>
          <a-textarea
            v-model="promoteForm.formulaExpr"
            :auto-size="{ minRows: 2, maxRows: 4 }"
            style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
          />
        </a-form-item>
        <a-form-item label="业务口径说明">
          <a-textarea
            v-model="promoteForm.bizCaliber"
            :auto-size="{ minRows: 2, maxRows: 3 }"
            placeholder="描述该指标的业务定义与使用场景"
          />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 保存为草稿应用弹窗 -->
    <a-modal v-model:visible="saveModalVisible" title="保存为数据应用草稿" ok-text="保存草稿" @ok="confirmSaveApp">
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

    <!-- 发布为只读查询报表弹窗（双态分享 - 发布态） -->
    <a-modal
      v-model:visible="publishModalVisible"
      title="发布为只读查询报表（唯一权威版本）"
      ok-text="发布并复制链接"
      @ok="confirmPublishReport"
    >
      <a-alert type="info" style="margin-bottom: 12px">
        发布后全局仅维护一份权威配置；接收者打开链接进入纯净只读视图，数据严格按查看者自身 RLS/CLS 权限自动隔离。
      </a-alert>
      <a-form :model="publishForm" layout="vertical" size="small">
        <a-form-item label="报表标题" required>
          <a-input v-model="publishForm.name" placeholder="例如：全国大区渠道营收查询大表" />
        </a-form-item>
        <a-form-item label="业务口径说明">
          <a-textarea v-model="publishForm.description" :auto-size="{ minRows: 2, maxRows: 3 }" placeholder="展示在只读报表顶部的说明文案" />
        </a-form-item>
        <a-form-item label="对查看者开放的筛选维度（默认已含日期范围）">
          <a-checkbox-group v-model="publishForm.exposedFilters">
            <a-checkbox v-for="d in currentDimensions" :key="d.dim_code" :value="d.dim_code">
              {{ d.dim_name || d.dim_code }}
            </a-checkbox>
          </a-checkbox-group>
        </a-form-item>
        <a-form-item label="查看者交互权限">
          <a-space size="large">
            <a-checkbox v-model="publishForm.allowExport">允许导出 Excel / CSV</a-checkbox>
            <a-checkbox v-model="publishForm.allowDrillthrough">允许底部分屏穿透明细</a-checkbox>
          </a-space>
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import {
  buildFilterTree,
  buildMetricQueryPayload,
  saveDataAppRemote,
  type AdHocMetricSpec,
  type FilterOperator,
  type SavedDataApp,
  type TableCalcSpec,
} from '../utils/dataAppsStore';
import OlapShelfBar from '../components/olap/OlapShelfBar.vue';
import OlapPivotTable, {
  type CellContextActionType,
  type CellDrillthroughPayload,
} from '../components/olap/OlapPivotTable.vue';
import OlapChartPanel from '../components/olap/OlapChartPanel.vue';
import SqlAdhocPanel from '../components/olap/SqlAdhocPanel.vue';
import {
  buildNestedColHeaderRows,
  DATE_PRESET_LABELS,
  formatMetricHeaderLabel,
  formatMetricValue,
  inferDefaultMetricFormat,
  parseHierarchyList,
  sortColTuples,
  type DrillStep,
  type MetricFormatConfig,
  type OlapChartKind,
  type PivotDataModel,
  type PublishOptions,
  type UiFilterItem,
  type UiHavingItem,
} from '../components/olap/olapTypes';

const MAX_PIVOT_COLS = 120;
const MAX_UNDO_STACK = 30;

const props = defineProps<{ initialApp?: SavedDataApp | null; allowHashRestore?: boolean }>();
const emit = defineEmits<{ (e: 'navigate', menu: string): void; (e: 'mode-change', mode: 'olap' | 'sql'): void }>();

const mode = ref<'olap' | 'sql'>('olap');
watch(mode, (val) => emit('mode-change', val));

// 双态分享：发布态只读报表状态
const isReadOnlyReport = ref(false);
const currentAppId = ref('');
const currentShortCode = ref('');
const forkNotice = ref('');
const reportMeta = reactive({ name: '', description: '' });
const publishOptions = reactive<PublishOptions>({
  exposedFilters: [],
  allowExport: true,
  allowDrillthrough: true,
});

const sidebarCollapsed = ref(false);
const shelfCollapsed = ref(false);
const vizRailCollapsed = ref(false);
const debugDrawerVisible = ref(false);
const autoQuery = ref(true);
const datasets = ref<any[]>([]);
const datasources = ref<any[]>([]);
const loading = ref(false);
const exportingStream = ref(false);
const queryRows = ref<any[]>([]);
const queryMeta = ref<any>(null);
const resultTab = ref<'pivot' | 'table' | 'chart'>('pivot');
const chartKind = ref<OlapChartKind>('bar');
const tableCalcMode = ref<'none' | 'rank' | 'running' | 'share'>('none');
const pivotTrueTotals = ref(true);
const activeVisualMetric = ref<string>('');
const simRole = ref('');
const simRegion = ref('华东区');

const sqlPanelRef = ref<InstanceType<typeof SqlAdhocPanel> | null>(null);
const sqlPanelState = reactive({ loading: false, hasRows: false });

// Drag & Drop state
const dragState = reactive<{ kind: 'dim' | 'metric' | ''; code: string; from: string; fromIdx: number }>({
  kind: '',
  code: '',
  from: '',
  fromIdx: -1,
});
const dragOverZone = ref('');

const dimCandidates = reactive<Record<string, string[]>>({});
const drillStack = ref<DrillStep[]>([]);

const olap = reactive({
  modelCode: 'sm_trade_order',
  rowDims: ['region_name'] as string[],
  colDims: ['channel'] as string[],
  metrics: ['pay_amount', 'paid_order_cnt'] as string[],
  adHocMetrics: [] as AdHocMetricSpec[],
  metricFormats: {} as Record<string, MetricFormatConfig>,
  filters: [] as UiFilterItem[],
  filterLogic: 'AND' as 'AND' | 'OR',
  having: [] as UiHavingItem[],
  startDate: '2026-11-01',
  endDate: '2026-11-30',
  dateRangePreset: '' as string,
  timeGranularity: '' as string | undefined,
  compareType: '' as string | undefined,
  orderBy: '' as string | undefined,
  orderDir: 'DESC' as string,
  limit: 500,
  useCache: true,
});

// Undo / Redo snapshot stack
const undoStack = ref<string[]>([]);
const redoStack = ref<string[]>([]);
let isRestoringSnapshot = false;

function captureOlapSnapshot(): string {
  return JSON.stringify({
    modelCode: olap.modelCode,
    rowDims: olap.rowDims,
    colDims: olap.colDims,
    metrics: olap.metrics,
    adHocMetrics: olap.adHocMetrics,
    metricFormats: olap.metricFormats,
    filters: olap.filters,
    filterLogic: olap.filterLogic,
    having: olap.having,
    startDate: olap.startDate,
    endDate: olap.endDate,
    dateRangePreset: olap.dateRangePreset,
    timeGranularity: olap.timeGranularity || '',
    compareType: olap.compareType || '',
    orderBy: olap.orderBy || '',
    orderDir: olap.orderDir,
    limit: olap.limit,
    drillStack: drillStack.value,
  });
}

function pushUndoSnapshot() {
  if (isRestoringSnapshot) return;
  const snap = captureOlapSnapshot();
  if (undoStack.value.length && undoStack.value[undoStack.value.length - 1] === snap) return;
  undoStack.value.push(snap);
  if (undoStack.value.length > MAX_UNDO_STACK) undoStack.value.shift();
  redoStack.value = [];
}

function applySnapshot(raw: string) {
  try {
    isRestoringSnapshot = true;
    const s = JSON.parse(raw);
    olap.modelCode = s.modelCode;
    olap.rowDims = [...(s.rowDims || [])];
    olap.colDims = [...(s.colDims || [])];
    olap.metrics = [...(s.metrics || [])];
    olap.adHocMetrics = [...(s.adHocMetrics || [])];
    olap.metricFormats = s.metricFormats ? JSON.parse(JSON.stringify(s.metricFormats)) : {};
    olap.filters = (s.filters || []).map((f: any) => restoreUiFilterItem(f));
    olap.filterLogic = s.filterLogic === 'OR' ? 'OR' : 'AND';
    olap.having = (s.having || []).map((h: any) => ({ ...h }));
    olap.startDate = s.startDate || '';
    olap.endDate = s.endDate || '';
    olap.dateRangePreset = s.dateRangePreset || '';
    olap.timeGranularity = s.timeGranularity || '';
    olap.compareType = s.compareType || '';
    olap.orderBy = s.orderBy || '';
    olap.orderDir = s.orderDir || 'DESC';
    olap.limit = s.limit || 500;
    drillStack.value = [...(s.drillStack || [])];
  } finally {
    isRestoringSnapshot = false;
  }
  runOlapQuery();
}

function undoOlap() {
  if (undoStack.value.length <= 1) return;
  const current = undoStack.value.pop()!;
  redoStack.value.push(current);
  applySnapshot(undoStack.value[undoStack.value.length - 1]);
}

function redoOlap() {
  if (!redoStack.value.length) return;
  const next = redoStack.value.pop()!;
  undoStack.value.push(next);
  applySnapshot(next);
}

function onGlobalKeydown(e: KeyboardEvent) {
  if (mode.value !== 'olap' || isReadOnlyReport.value) return;
  const tag = (e.target as HTMLElement)?.tagName;
  if (tag === 'INPUT' || tag === 'TEXTAREA') return;
  if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'z') {
    e.preventDefault();
    if (e.shiftKey) redoOlap();
    else undoOlap();
  }
}

// Save & Publish modals
const saveModalVisible = ref(false);
const saveForm = reactive({
  name: '',
  description: '',
  chartType: 'pivot' as 'pivot' | 'bar' | 'line' | 'table',
});

const publishModalVisible = ref(false);
const publishForm = reactive({
  name: '',
  description: '',
  exposedFilters: [] as string[],
  allowExport: true,
  allowDrillthrough: true,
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

const fieldSearchKeyword = ref('');
const currentDimensions = computed<any[]>(() => currentDataset.value?.dimensions || []);
const currentMetrics = computed<any[]>(() => currentDataset.value?.metrics || []);

const filteredDimensions = computed<any[]>(() => {
  const kw = fieldSearchKeyword.value.trim().toLowerCase();
  if (!kw) return currentDimensions.value;
  return currentDimensions.value.filter(
    (d) =>
      String(d.dim_name || '').toLowerCase().includes(kw) ||
      String(d.dim_code || '').toLowerCase().includes(kw) ||
      String(d.folder || '').toLowerCase().includes(kw)
  );
});

const collapsedDimFolders = reactive<Record<string, boolean>>({});
function toggleDimFolder(folder: string) {
  collapsedDimFolders[folder] = !collapsedDimFolders[folder];
}

const groupedDimensions = computed(() => {
  const dims = filteredDimensions.value;
  const hasFolders = dims.some((d) => String(d.folder || '').trim().length > 0);
  if (!hasFolders) {
    return { hasFolders: false, groups: [{ folder: '', dims }] };
  }
  const map = new Map<string, any[]>();
  for (const d of dims) {
    const folder = String(d.folder || '').trim() || '未分组';
    if (!map.has(folder)) map.set(folder, []);
    map.get(folder)!.push(d);
  }
  return {
    hasFolders: true,
    groups: Array.from(map.entries()).map(([folder, list]) => ({ folder, dims: list })),
  };
});

const filteredMetrics = computed<any[]>(() => {
  const kw = fieldSearchKeyword.value.trim().toLowerCase();
  if (!kw) return currentMetrics.value;
  return currentMetrics.value.filter(
    (m) =>
      String(m.metric_name || '').toLowerCase().includes(kw) ||
      String(m.metric_code || '').toLowerCase().includes(kw)
  );
});

const unusedDimensions = computed(() =>
  currentDimensions.value.filter(
    (d) => !olap.rowDims.includes(d.dim_code) && !olap.colDims.includes(d.dim_code)
  )
);

const dimNameMap = computed<Record<string, string>>(() => {
  const m: Record<string, string> = {};
  for (const d of currentDimensions.value) m[d.dim_code] = d.dim_name || d.dim_code;
  return m;
});

const metricNameMap = computed<Record<string, string>>(() => {
  const m: Record<string, string> = {};
  for (const mt of currentMetrics.value) m[mt.metric_code] = mt.metric_name || mt.metric_code;
  for (const am of olap.adHocMetrics) m[am.code] = am.label || am.code;
  return m;
});

const metricUnitMap = computed<Record<string, string>>(() => {
  const m: Record<string, string> = {};
  for (const mt of currentMetrics.value) {
    if (mt.unit) m[mt.metric_code] = mt.unit;
  }
  return m;
});

// 合并元数据自动推断默认格式与用户列级独立覆盖配置
const effectiveMetricFormats = computed<Record<string, MetricFormatConfig>>(() => {
  const res: Record<string, MetricFormatConfig> = {};
  for (const mt of currentMetrics.value) {
    const def = inferDefaultMetricFormat(mt);
    res[mt.metric_code] = olap.metricFormats[mt.metric_code]
      ? { ...def, ...olap.metricFormats[mt.metric_code] }
      : def;
  }
  for (const am of olap.adHocMetrics) {
    const def = inferDefaultMetricFormat({ metric_code: am.code, metric_name: am.label });
    res[am.code] = olap.metricFormats[am.code] ? { ...def, ...olap.metricFormats[am.code] } : def;
  }
  return res;
});

function updateMetricFormat(code: string, patch: Partial<MetricFormatConfig>) {
  const base = effectiveMetricFormats.value[code] || inferDefaultMetricFormat({ metric_code: code });
  olap.metricFormats = {
    ...olap.metricFormats,
    [code]: { ...base, ...patch },
  };
  pushUndoSnapshot();
}

function resetMetricFormat(code: string) {
  const next = { ...olap.metricFormats };
  delete next[code];
  olap.metricFormats = next;
  pushUndoSnapshot();
}

function formatMetricByCode(val: any, code: string): string {
  const cfg = effectiveMetricFormats.value[code];
  return cfg ? formatMetricValue(val, cfg) : formatMetricValue(val);
}

// Viewer exposed filter helpers
const viewerDatePresetLabel = computed(() =>
  olap.dateRangePreset ? DATE_PRESET_LABELS[olap.dateRangePreset] || olap.dateRangePreset : ''
);

const viewerDateRange = computed<string[]>({
  get: () => (olap.startDate && olap.endDate ? [olap.startDate, olap.endDate] : []),
  set: (val: string[]) => {
    olap.dateRangePreset = '';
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

function getViewerFilterValues(dimCode: string): string[] {
  const flt = olap.filters.find((f) => f.dim === dimCode && (f.op === 'IN' || f.op === 'EQ'));
  return flt ? normalizeFilterValues(flt) : [];
}

function setViewerFilterValues(dimCode: string, vals: string[]) {
  const clean = (vals || []).map((v) => String(v).trim()).filter(Boolean);
  const idx = olap.filters.findIndex((f) => f.dim === dimCode && (f.op === 'IN' || f.op === 'EQ'));
  if (!clean.length) {
    if (idx >= 0) olap.filters.splice(idx, 1);
  } else if (idx >= 0) {
    olap.filters[idx].op = 'IN';
    olap.filters[idx].values = clean;
    olap.filters[idx].value = clean.join(',');
  } else {
    olap.filters.push({ dim: dimCode, op: 'IN', value: clean.join(','), valEnd: '', values: clean });
  }
  scheduleAutoQuery();
}

const detailOnlyRows = computed(() =>
  queryRows.value.filter((r) => r._grouping_id === undefined || r._grouping_id === null || Number(r._grouping_id) === 0)
);

const rawResultKeys = computed(() =>
  detailOnlyRows.value.length
    ? Object.keys(detailOnlyRows.value[0]).filter((k) => k !== '_grouping_id')
    : []
);

const computedDetailRows = computed(() => {
  const rows = detailOnlyRows.value;
  if (!rows.length || tableCalcMode.value === 'none' || !activeVisualMetric.value) {
    return rows;
  }
  const sample = rows[0];
  if (tableCalcMode.value === 'rank' && sample._calc_rank !== undefined) return rows;
  if (tableCalcMode.value === 'running' && sample._calc_running !== undefined) return rows;
  if (tableCalcMode.value === 'share' && sample._calc_share !== undefined) {
    return rows.map((r) => ({
      ...r,
      _calc_share: (Number(r._calc_share || 0) * 100).toFixed(1),
    }));
  }
  const mKey = activeVisualMetric.value;
  const total = rows.reduce((s, r) => s + Number(r[mKey] || 0), 0);
  const sortedVals = [...rows].map((r) => Number(r[mKey] || 0)).sort((a, b) => b - a);
  let running = 0;
  return rows.map((r) => {
    const v = Number(r[mKey] || 0);
    running += v;
    if (tableCalcMode.value === 'rank') return { ...r, _calc_rank: sortedVals.indexOf(v) + 1 };
    if (tableCalcMode.value === 'running') return { ...r, _calc_running: Math.round(running * 100) / 100 };
    return { ...r, _calc_share: total === 0 ? '0.0' : ((v / total) * 100).toFixed(1) };
  });
});

const detailTableKeys = computed(() => {
  const base = rawResultKeys.value;
  const extra = tableCalcMode.value === 'rank'
    ? '_calc_rank'
    : tableCalcMode.value === 'running'
      ? '_calc_running'
      : tableCalcMode.value === 'share'
        ? '_calc_share'
        : '';
  if (extra && !base.includes(extra)) return [...base, extra];
  return base;
});

function detailColTitle(col: string) {
  if (col === '_calc_rank') return '排名 (Rank)';
  if (col === '_calc_running') return '累计求和';
  if (col === '_calc_share') return '总计占比';
  if (metricNameMap.value[col]) {
    return formatMetricHeaderLabel(metricNameMap.value[col], effectiveMetricFormats.value[col], metricUnitMap.value[col]);
  }
  return dimNameMap.value[col] || col;
}

const numericColumns = computed(() => {
  const rows = detailOnlyRows.value;
  if (!rows.length) return [];
  const sample = rows[0];
  return Object.keys(sample).filter(
    (k) =>
      typeof sample[k] === 'number' &&
      !k.endsWith('_growth_rate') &&
      k !== '_grouping_id' &&
      !k.startsWith('_calc_')
  );
});

watch(numericColumns, (cols) => {
  if (cols.length && !cols.includes(activeVisualMetric.value)) {
    activeVisualMetric.value = cols[0];
  }
});

const pivotData = computed<PivotDataModel | null>(() => {
  const detailRows = detailOnlyRows.value;
  if (!detailRows.length || !numericColumns.value.length) return null;
  let rDims = [...olap.rowDims];
  let cDims = [...olap.colDims];
  if (!cDims.length && rDims.length >= 2) {
    cDims = [rDims[rDims.length - 1]];
    rDims = rDims.slice(0, -1);
  }
  if (!rDims.length || !cDims.length) return null;

  const allMetricCodes = [...olap.metrics, ...olap.adHocMetrics.map((a) => a.code)];
  const metrics = allMetricCodes.filter((m) => numericColumns.value.includes(m));
  if (!metrics.length) return null;

  const hasMultiRowDims = rDims.length > 1;
  const colTupleMap = new Map<string, string[]>();
  const colTotals: Record<string, Record<string, number>> = {};
  const grandTotals: Record<string, number> = {};
  const maxByMetric: Record<string, number> = {};
  const minByMetric: Record<string, number> = {};
  metrics.forEach((m) => {
    grandTotals[m] = 0;
    maxByMetric[m] = 1;
    minByMetric[m] = Infinity;
  });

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

  for (const row of detailRows) {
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
      if (child.cells[ck][m] < minByMetric[m]) minByMetric[m] = child.cells[ck][m];
    }
  }

  metrics.forEach((m) => {
    if (!Number.isFinite(minByMetric[m])) minByMetric[m] = 0;
  });

  const summaryRows = queryRows.value.filter((r) => Number(r._grouping_id || 0) > 0);
  for (const sRow of summaryRows) {
    const allRowNull = rDims.every((d) => sRow[d] === null || sRow[d] === undefined);
    const allColNull = cDims.every((d) => sRow[d] === null || sRow[d] === undefined);
    if (allRowNull && allColNull) {
      for (const m of metrics) {
        if (sRow[m] !== null && sRow[m] !== undefined) grandTotals[m] = Number(sRow[m]);
      }
    } else if (!allRowNull && allColNull) {
      const rTuple = rDims.map((d) => String(sRow[d] ?? '空'));
      const grp = groupMap.get(rTuple[0]);
      const child = grp?.childMap.get(rTuple.join(' / '));
      if (child) {
        for (const m of metrics) {
          if (sRow[m] !== null && sRow[m] !== undefined) child.rowTotals[m] = Number(sRow[m]);
        }
      }
    } else if (allRowNull && !allColNull) {
      const ck = cDims.map((d) => String(sRow[d] ?? '空')).join(' / ');
      if (!colTotals[ck]) colTotals[ck] = {};
      for (const m of metrics) {
        if (sRow[m] !== null && sRow[m] !== undefined) colTotals[ck][m] = Number(sRow[m]);
      }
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

  const tabularRows: PivotDataModel['tabularRows'] = [];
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
    rowDimCodes: rDims,
    colDimCodes: cDims,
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
    minByMetric,
  };
});

function collectShareableState() {
  return {
    modelCode: olap.modelCode,
    rowDims: olap.rowDims,
    colDims: olap.colDims,
    metrics: olap.metrics,
    adHocMetrics: olap.adHocMetrics,
    metricFormats: olap.metricFormats,
    filterLogic: olap.filterLogic,
    filters: olap.filters.map((f) => ({
      dim: f.dim,
      op: f.op,
      value: f.value,
      valEnd: f.valEnd,
      values: normalizeFilterValues(f),
    })),
    having: olap.having.filter((h) => h.metric && h.value !== undefined),
    startDate: olap.startDate,
    endDate: olap.endDate,
    dateRangePreset: olap.dateRangePreset,
    timeGranularity: olap.timeGranularity,
    compareType: olap.compareType,
    orderBy: olap.orderBy,
    orderDir: olap.orderDir,
    limit: olap.limit,
    resultTab: resultTab.value,
    chartKind: chartKind.value,
  };
}

// 双态分享 1：编辑态副本分享（独立 Fork，接收者编辑后与原作者彻底解耦）
async function shareForkLink() {
  try {
    const state = { ...collectShareableState(), shareKind: 'FORK' };
    try {
      const res = await dmpApi.createAppShortLink(state);
      const shortUrl = `${window.location.origin}${window.location.pathname}#/adhoc?s=${res.shortCode}`;
      await navigator.clipboard.writeText(shortUrl);
      Message.success(`已复制编辑态副本链接（#${res.shortCode}），他人打开即拥有独立草稿`);
      return;
    } catch {
      // 离线降级
    }
    const encoded = btoa(unescape(encodeURIComponent(JSON.stringify(state))));
    const shareUrl = `${window.location.origin}${window.location.pathname}#/adhoc?q=${encoded}`;
    await navigator.clipboard.writeText(shareUrl);
    Message.success('已复制编辑态副本链接，他人打开即可独立编辑');
  } catch (e: any) {
    Message.error(e.message || '生成副本链接失败');
  }
}

// 双态分享 2：发布为只读查询报表（唯一权威版本 + 按查看者 RLS/CLS 隔离）
function openPublishModal() {
  publishForm.name = reportMeta.name || `${currentDataset.value?.model_name || olap.modelCode} - 查询报表`;
  publishForm.description =
    reportMeta.description ||
    `维度：${[...olap.rowDims, ...olap.colDims].map((d) => dimNameMap.value[d] || d).join(' × ')}；指标：${olap.metrics.map((m) => metricNameMap.value[m] || m).join('、')}`;
  publishForm.exposedFilters = publishOptions.exposedFilters.length
    ? [...publishOptions.exposedFilters]
    : [...olap.rowDims, ...olap.colDims].slice(0, 3);
  publishForm.allowExport = publishOptions.allowExport;
  publishForm.allowDrillthrough = publishOptions.allowDrillthrough;
  publishModalVisible.value = true;
}

async function confirmPublishReport() {
  if (!publishForm.name.trim()) {
    Message.warning('请输入报表标题');
    return;
  }
  const appId = currentAppId.value || `rpt_${Date.now()}`;
  const app: SavedDataApp = {
    id: appId,
    shortCode: currentShortCode.value || undefined,
    name: publishForm.name.trim(),
    description: publishForm.description.trim(),
    chartType: pivotData.value ? 'pivot' : chartKind.value === 'line' ? 'line' : 'bar',
    modelCode: olap.modelCode,
    rowDims: [...olap.rowDims],
    colDims: [...olap.colDims],
    metrics: [...olap.metrics],
    adHocMetrics: [...olap.adHocMetrics],
    metricFormats: JSON.parse(JSON.stringify(olap.metricFormats)),
    publishMode: 'PUBLISHED',
    publishOptions: {
      exposedFilters: [...publishForm.exposedFilters],
      allowExport: publishForm.allowExport,
      allowDrillthrough: publishForm.allowDrillthrough,
    },
    filterLogic: olap.filterLogic,
    filters: olap.filters.map((f) => ({
      dim: f.dim,
      op: f.op,
      value: f.value,
      values: normalizeFilterValues(f),
    })),
    having: olap.having.filter((h) => h.metric && h.value !== undefined) as any,
    startDate: olap.startDate,
    endDate: olap.endDate,
    dateRangePreset: olap.dateRangePreset || '',
    timeGranularity: olap.timeGranularity || '',
    compareType: olap.compareType || '',
    orderBy: olap.orderBy || '',
    orderDir: olap.orderDir || 'DESC',
    limit: olap.limit,
    updatedAt: new Date().toISOString().slice(0, 10),
  };

  const list = await saveDataAppRemote(dmpApi, app);
  const saved = list.find((item) => item.id === appId);
  currentAppId.value = appId;
  currentShortCode.value = saved?.shortCode || '';
  reportMeta.name = app.name;
  reportMeta.description = app.description;
  publishOptions.exposedFilters = [...publishForm.exposedFilters];
  publishOptions.allowExport = publishForm.allowExport;
  publishOptions.allowDrillthrough = publishForm.allowDrillthrough;
  publishModalVisible.value = false;

  if (currentShortCode.value) {
    const rptUrl = `${window.location.origin}${window.location.pathname}#/adhoc?r=${currentShortCode.value}`;
    try {
      await navigator.clipboard.writeText(rptUrl);
      Message.success(`已发布为只读查询报表并复制链接（#/adhoc?r=${currentShortCode.value}）`);
    } catch {
      Message.success(`已发布为只读查询报表，短码：${currentShortCode.value}`);
    }
  } else {
    Message.success('已发布为只读查询报表并同步至「数据看板」');
  }
}

function forkPublishedReport() {
  isReadOnlyReport.value = false;
  currentAppId.value = '';
  currentShortCode.value = '';
  forkNotice.value = '已基于只读报表创建您的独立编辑副本';
  window.history.replaceState(null, '', '#/adhoc');
  Message.success('已切换至独立编辑态副本，您的修改不会影响已发布报表');
}

function applyRestoredState(state: any, options: { asReadOnlyReport?: boolean; asFork?: boolean } = {}): boolean {
  if (!state?.modelCode) return false;
  olap.modelCode = state.modelCode;
  olap.rowDims = state.rowDims || [];
  olap.colDims = state.colDims || [];
  olap.metrics = state.metrics || [];
  olap.adHocMetrics = Array.isArray(state.adHocMetrics) ? state.adHocMetrics : [];
  olap.metricFormats = state.metricFormats ? JSON.parse(JSON.stringify(state.metricFormats)) : {};
  olap.filterLogic = state.filterLogic === 'OR' ? 'OR' : 'AND';
  olap.filters = (state.filters || []).map((f: any) => restoreUiFilterItem(f));
  olap.having = (state.having || []).map((h: any) => ({ metric: h.metric, op: h.op || '>', value: Number(h.value) }));
  olap.startDate = state.startDate || '';
  olap.endDate = state.endDate || '';
  olap.dateRangePreset = state.dateRangePreset || '';
  olap.timeGranularity = state.timeGranularity || '';
  olap.compareType = state.compareType || '';
  olap.orderBy = state.orderBy || '';
  olap.orderDir = state.orderDir || 'DESC';
  olap.limit = state.limit || 500;
  if (state.resultTab && ['pivot', 'table', 'chart'].includes(state.resultTab)) {
    resultTab.value = state.resultTab;
  } else if (state.chartType === 'line' || state.chartType === 'bar') {
    resultTab.value = 'chart';
    chartKind.value = state.chartType;
  } else if (state.chartType === 'table') {
    resultTab.value = 'table';
  } else {
    resultTab.value = 'pivot';
  }
  if (state.chartKind) chartKind.value = state.chartKind;

  if (options.asReadOnlyReport) {
    isReadOnlyReport.value = true;
    simRole.value = '';
    currentAppId.value = state.id || '';
    currentShortCode.value = state.shortCode || '';
    reportMeta.name = state.name || '已发布查询报表';
    reportMeta.description = state.description || '';
    publishOptions.exposedFilters = state.publishOptions?.exposedFilters || [];
    publishOptions.allowExport = state.publishOptions?.allowExport !== false;
    publishOptions.allowDrillthrough = state.publishOptions?.allowDrillthrough !== false;
  } else if (options.asFork) {
    isReadOnlyReport.value = false;
    currentAppId.value = '';
    currentShortCode.value = '';
    forkNotice.value = '已基于分享快照创建独立副本（修改不影响原作者）';
  }
  return true;
}

async function tryRestoreFromHash(): Promise<boolean> {
  // 1) 发布态只读查询报表：#/adhoc?r=<shortCode>
  const reportMatch = window.location.hash.match(/[?&]r=([a-zA-Z0-9_-]+)/);
  if (reportMatch) {
    try {
      const state = await dmpApi.resolveAppShortLink(reportMatch[1]);
      return applyRestoredState(state, { asReadOnlyReport: true });
    } catch {
      return false;
    }
  }
  // 2) 编辑态独立副本分享：#/adhoc?s=<shortCode>
  const shortMatch = window.location.hash.match(/[?&]s=([a-zA-Z0-9_-]+)/);
  if (shortMatch) {
    try {
      const state = await dmpApi.resolveAppShortLink(shortMatch[1]);
      return applyRestoredState(state, { asFork: true });
    } catch {
      return false;
    }
  }
  // 3) 兼容旧 Base64 分享：#/adhoc?q=<base64>
  const match = window.location.hash.match(/[?&]q=([^&]+)/);
  if (!match) return false;
  try {
    const state = JSON.parse(decodeURIComponent(escape(atob(match[1]))));
    return applyRestoredState(state, { asFork: true });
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
    if (olap.metrics.length === 1 && !olap.adHocMetrics.length) {
      Message.warning('至少保留一个度量指标');
      return;
    }
    olap.metrics.splice(idx, 1);
  } else {
    olap.metrics.push(code);
  }
  scheduleAutoQuery();
}

function normalizeFilterValues(flt: UiFilterItem): string[] {
  if (flt.op === 'IS_NULL' || flt.op === 'IS_NOT_NULL') return [];
  if (flt.op === 'BETWEEN') {
    return [flt.value || '', flt.valEnd || ''].map((s) => s.trim()).filter(Boolean);
  }
  if (flt.op === 'LIKE' || flt.op === 'NOT_LIKE') {
    return flt.value?.trim() ? [flt.value.trim()] : [];
  }
  if (Array.isArray(flt.values)) {
    return flt.values.map((v) => String(v ?? '').trim()).filter(Boolean);
  }
  if (typeof flt.values === 'string' && flt.values.trim()) {
    return [flt.values.trim()];
  }
  return flt.value ? flt.value.split(',').map((s) => s.trim()).filter(Boolean) : [];
}

function restoreUiFilterItem(f: any): UiFilterItem {
  const op: FilterOperator = f.op || 'IN';
  const arr: string[] = Array.isArray(f.values)
    ? f.values.map((v: any) => String(v ?? '').trim()).filter(Boolean)
    : f.value
      ? String(f.value).split(',').map((s) => s.trim()).filter(Boolean)
      : [];
  return {
    dim: f.dim || '',
    op,
    value: op === 'BETWEEN' ? (arr[0] || f.value || '') : (f.value || arr.join(',')),
    valEnd: op === 'BETWEEN' ? (f.valEnd || arr[1] || '') : '',
    values: op === 'EQ' || op === 'NE' ? (arr[0] || '') : arr,
  };
}

function buildRoleHeaders(): Record<string, string> {
  if (isReadOnlyReport.value) return {};
  const headers: Record<string, string> = {};
  if (simRole.value) headers['X-User-Role'] = encodeURIComponent(simRole.value);
  if (simRole.value === 'regional_manager' && simRegion.value) {
    headers['X-User-Region'] = encodeURIComponent(simRegion.value);
  }
  return headers;
}

let dimSearchTimer: number | null = null;
function onDimCandidateSearch(dimCode: string, keyword: string) {
  if (!dimCode) return;
  if (dimSearchTimer) window.clearTimeout(dimSearchTimer);
  dimSearchTimer = window.setTimeout(() => ensureDimCandidates(dimCode, keyword), 260);
}

async function ensureDimCandidates(dimCode: string, keyword = '') {
  if (!dimCode || !olap.modelCode) return;
  try {
    const normalizedFilters = olap.filters.map((f) => ({
      dim: f.dim,
      op: f.op,
      value: f.value,
      values: normalizeFilterValues(f),
    }));
    const res = await dmpApi.queryDimensionValues(
      {
        modelCode: olap.modelCode,
        dimCode,
        keyword: keyword.trim() || undefined,
        limit: 80,
        startDate: olap.dateRangePreset ? undefined : olap.startDate || undefined,
        endDate: olap.dateRangePreset ? undefined : olap.endDate || undefined,
        dateRangePreset: olap.dateRangePreset || undefined,
        filterTree: buildFilterTree(normalizedFilters, olap.filterLogic),
      },
      buildRoleHeaders()
    );
    dimCandidates[dimCode] = Array.from(
      new Set((res.items || []).map((v: any) => String(v ?? '')).filter(Boolean))
    );
  } catch {
    dimCandidates[dimCode] = dimCandidates[dimCode] || [];
  }
}

function addFilterForDim(dimCode: string) {
  olap.filters.push({ dim: dimCode, op: 'IN', value: '', valEnd: '', values: [] });
  ensureDimCandidates(dimCode);
}

function onFilterDimChange(flt: UiFilterItem) {
  flt.value = '';
  flt.valEnd = '';
  flt.values = flt.op === 'EQ' || flt.op === 'NE' ? '' : [];
  ensureDimCandidates(flt.dim);
}

function onFilterOpChange(flt: UiFilterItem) {
  const prev = normalizeFilterValues(flt);
  if (flt.op === 'EQ' || flt.op === 'NE') {
    flt.values = prev[0] || '';
    flt.value = prev[0] || '';
  } else if (flt.op === 'IN' || flt.op === 'NOT_IN') {
    flt.values = prev;
    flt.value = prev.join(',');
  } else if (flt.op === 'LIKE' || flt.op === 'NOT_LIKE') {
    flt.value = prev[0] || '';
    flt.values = [];
  } else if (flt.op === 'BETWEEN') {
    flt.value = prev[0] || '';
    flt.valEnd = prev[1] || '';
    flt.values = [];
  } else {
    flt.value = '';
    flt.valEnd = '';
    flt.values = [];
  }
  scheduleAutoQuery();
}

function syncFilterValue(flt: UiFilterItem) {
  flt.value = normalizeFilterValues(flt).join(',');
  scheduleAutoQuery();
}

function syncFilterTextValue(flt: UiFilterItem) {
  flt.values = flt.value?.trim() ? [flt.value.trim()] : [];
  scheduleAutoQuery();
}

function syncFilterRangeValue(flt: UiFilterItem) {
  flt.values = [flt.value || '', flt.valEnd || ''].map((s) => s.trim()).filter(Boolean);
  if (flt.values.length >= 2) scheduleAutoQuery();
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

function applyDatePreset(preset: 'LAST_7D' | 'LAST_30D' | 'WTD' | 'MTD' | 'QTD' | 'YTD' | 'LAST_MONTH' | 'nov' | 'all') {
  if (preset === 'all') {
    olap.dateRangePreset = '';
    olap.startDate = '';
    olap.endDate = '';
  } else if (preset === 'nov') {
    olap.dateRangePreset = '';
    olap.startDate = '2026-11-01';
    olap.endDate = '2026-11-30';
  } else {
    olap.startDate = '';
    olap.endDate = '';
    olap.dateRangePreset = preset;
  }
  scheduleAutoQuery();
}

function clearDatePreset() {
  olap.dateRangePreset = '';
  scheduleAutoQuery();
}

function resolveNextDrillDim(currentDim: string, explicitTarget?: string): string | null {
  if (explicitTarget && currentDimensions.value.some((d) => d.dim_code === explicitTarget)) {
    return explicitTarget;
  }
  const curDimObj = currentDimensions.value.find((d) => d.dim_code === currentDim);
  const hier = parseHierarchyList(curDimObj?.hierarchy_cfg || curDimObj?.hierarchy);
  if (hier.length) {
    const idx = hier.indexOf(currentDim);
    const nextInHier = idx >= 0 ? hier[idx + 1] : hier.find((c) => c !== currentDim);
    if (nextInHier && currentDimensions.value.some((d) => d.dim_code === nextInHier)) {
      return nextInHier;
    }
  }
  return unusedDimensions.value[0]?.dim_code || null;
}

function drillIntoValue(rawVal: string, targetDim?: string) {
  if (!rawVal || !olap.rowDims.length) return;
  const currentDim = olap.rowDims[0];
  const val = rawVal.split(' / ')[0];
  const nextDimCode = resolveNextDrillDim(currentDim, targetDim);
  if (!nextDimCode) {
    Message.info('当前模型已无更多可下钻的剩余维度');
    return;
  }
  drillStack.value.push({ dim: currentDim, val, prevRowDims: [...olap.rowDims] });
  const existing = olap.filters.find((f) => f.dim === currentDim);
  if (existing) {
    existing.op = 'IN';
    existing.values = [val];
    existing.value = val;
  } else {
    olap.filters.push({ dim: currentDim, op: 'IN', value: val, valEnd: '', values: [val] });
  }
  olap.colDims = olap.colDims.filter((c) => c !== nextDimCode);
  olap.rowDims = [nextDimCode];
  runOlapQuery();
}

function drillBack() {
  const last = drillStack.value.pop();
  if (!last) return;
  olap.filters = olap.filters.filter((f) => !(f.dim === last.dim && f.value === last.val));
  olap.rowDims = last.prevRowDims;
  runOlapQuery();
}

function drillBackTo(targetIdx: number) {
  if (targetIdx < 0 || targetIdx >= drillStack.value.length) return;
  while (drillStack.value.length > targetIdx) {
    const popped = drillStack.value.pop()!;
    olap.filters = olap.filters.filter((f) => !(f.dim === popped.dim && f.value === popped.val));
    olap.rowDims = popped.prevRowDims;
  }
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
  olap.adHocMetrics = [];
  olap.metricFormats = {};
  olap.filters = [];
  olap.filterLogic = 'AND';
  olap.having = [];
  drillStack.value = [];
  drillthroughState.visible = false;
  runOlapQuery();
}

function resetOlap() {
  onModelChange();
}

watch(
  () => [
    olap.timeGranularity,
    olap.compareType,
    olap.orderBy,
    olap.orderDir,
    olap.limit,
    simRole.value,
    simRegion.value,
    tableCalcMode.value,
    pivotTrueTotals.value,
  ],
  () => scheduleAutoQuery()
);

watch(activeVisualMetric, () => {
  if (tableCalcMode.value !== 'none') scheduleAutoQuery();
});

function buildCurrentQueryPayload() {
  const normalizedFilters = olap.filters.map((f) => ({
    dim: f.dim,
    op: f.op,
    value: f.value,
    values: normalizeFilterValues(f),
  }));
  const hasPivotCross =
    (olap.rowDims.length > 0 && olap.colDims.length > 0) || olap.rowDims.length >= 2;
  const effRowDims =
    olap.colDims.length > 0
      ? olap.rowDims
      : olap.rowDims.length >= 2
        ? olap.rowDims.slice(0, -1)
        : olap.rowDims;
  const effColDims =
    olap.colDims.length > 0
      ? olap.colDims
      : olap.rowDims.length >= 2
        ? [olap.rowDims[olap.rowDims.length - 1]]
        : [];

  const tableCalcs: TableCalcSpec[] = [];
  const calcMetric = activeVisualMetric.value || olap.metrics[0];
  if (tableCalcMode.value !== 'none' && calcMetric) {
    if (tableCalcMode.value === 'rank') {
      tableCalcs.push({ type: 'RANK', metric: calcMetric, orderBy: calcMetric, orderDir: 'DESC', alias: '_calc_rank' });
    } else if (tableCalcMode.value === 'running') {
      tableCalcs.push({
        type: 'RUNNING_SUM',
        metric: calcMetric,
        orderBy: olap.orderBy || calcMetric,
        orderDir: (olap.orderDir as 'ASC' | 'DESC') || 'DESC',
        alias: '_calc_running',
      });
    } else if (tableCalcMode.value === 'share') {
      tableCalcs.push({ type: 'PCT_OF_TOTAL', metric: calcMetric, alias: '_calc_share' });
    }
  }

  const enableTrueTotals =
    pivotTrueTotals.value && hasPivotCross && !olap.compareType && tableCalcs.length === 0;

  return buildMetricQueryPayload({
    ...olap,
    rowDims: effRowDims,
    colDims: effColDims,
    filters: normalizedFilters,
    filterLogic: olap.filterLogic,
    pivotTotalMode: enableTrueTotals ? 'BOTH' : 'NONE',
    tableCalcs: tableCalcs.length ? tableCalcs : undefined,
    having: olap.having.filter((h) => h.metric && h.value !== undefined) as any,
  });
}

// 画布临时计算字段状态与弹窗
const adHocModalVisible = ref(false);
const adHocForm = reactive({
  mode: 'expr' as 'expr' | 'agg',
  code: '',
  label: '',
  expr: '',
  aggType: 'COUNT_DISTINCT' as 'SUM' | 'AVG' | 'COUNT' | 'COUNT_DISTINCT' | 'MAX' | 'MIN',
  field: '',
});

function openAdHocMetricModal() {
  adHocForm.code = `calc_${olap.adHocMetrics.length + 1}`;
  adHocForm.label = '';
  adHocForm.expr = '';
  adHocForm.field = currentDimensions.value[0]?.dim_code || '';
  adHocModalVisible.value = true;
}

function confirmAddAdHocMetric() {
  const code = adHocForm.code.trim();
  if (!/^[a-zA-Z_][a-zA-Z0-9_]*$/.test(code)) {
    Message.warning('字段英文编码须以字母或下划线开头，仅含字母/数字/下划线');
    return;
  }
  const label = adHocForm.label.trim() || code;
  if (adHocForm.mode === 'expr') {
    if (!adHocForm.expr.trim()) {
      Message.warning('请输入计算公式');
      return;
    }
    olap.adHocMetrics.push({ code, label, expr: adHocForm.expr.trim() });
  } else {
    if (!adHocForm.field.trim()) {
      Message.warning('请选择或输入聚合目标字段');
      return;
    }
    olap.adHocMetrics.push({ code, label, aggType: adHocForm.aggType, field: adHocForm.field.trim() });
  }
  adHocModalVisible.value = false;
  runOlapQuery();
}

function removeAdHocMetric(idx: number) {
  olap.adHocMetrics.splice(idx, 1);
  scheduleAutoQuery();
}

// 画布计算字段一键沉淀为正式语义指标
const promoteModalVisible = ref(false);
const promoteSaving = ref(false);
const promoteForm = reactive({
  sourceIdx: -1,
  sourceCode: '',
  metricCode: '',
  metricName: '',
  metricType: 'COMPOSITE' as 'ATOMIC' | 'DERIVED' | 'COMPOSITE',
  aggType: 'EXPR',
  formulaExpr: '',
  unit: '',
  bizCaliber: '',
});

function buildFormalFormulaFromAdHoc(am: AdHocMetricSpec): { formulaExpr: string; metricType: 'ATOMIC' | 'DERIVED' | 'COMPOSITE'; aggType: string } {
  if (am.expr && am.expr.trim()) {
    let expr = am.expr.trim();
    const knownCodes = currentMetrics.value
      .map((m) => String(m.metric_code || ''))
      .filter(Boolean)
      .sort((a, b) => b.length - a.length);
    for (const code of knownCodes) {
      const escaped = code.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      // 将尚未包裹在 {{...}} 中的已知指标编码统一升级为 {{metric_code}}
      expr = expr.replace(new RegExp(`(?<!\\{\\{\\s*)\\b${escaped}\\b(?!\\s*\\}\\})`, 'g'), `{{${code}}}`);
    }
    return { formulaExpr: expr, metricType: 'COMPOSITE', aggType: 'EXPR' };
  }
  const agg = String(am.aggType || 'SUM').toUpperCase();
  const field = String(am.field || '').trim();
  const matchedDim = currentDimensions.value.find((d) => d.dim_code === field);
  const colExpr = matchedDim?.sql_expr ? String(matchedDim.sql_expr) : (field.includes('.') ? field : `t.${field}`);
  const formulaExpr = agg === 'COUNT_DISTINCT' ? `COUNT(DISTINCT ${colExpr})` : `${agg}(${colExpr})`;
  return { formulaExpr, metricType: 'ATOMIC', aggType: agg };
}

function openPromoteAdHocModal(am: AdHocMetricSpec, idx: number) {
  const { formulaExpr, metricType, aggType } = buildFormalFormulaFromAdHoc(am);
  promoteForm.sourceIdx = idx;
  promoteForm.sourceCode = am.code;
  promoteForm.metricCode = am.code;
  promoteForm.metricName = am.label || am.code;
  promoteForm.metricType = metricType;
  promoteForm.aggType = aggType;
  promoteForm.formulaExpr = formulaExpr;
  promoteForm.unit = '';
  promoteForm.bizCaliber = `由自助分析画布计算字段「${am.label || am.code}」沉淀`;
  promoteModalVisible.value = true;
}

async function confirmPromoteAdHocMetric() {
  const code = promoteForm.metricCode.trim();
  const name = promoteForm.metricName.trim();
  const formulaExpr = promoteForm.formulaExpr.trim();
  if (!/^[a-zA-Z_][a-zA-Z0-9_]*$/.test(code)) {
    Message.warning('正式指标编码须以字母或下划线开头，仅含字母/数字/下划线');
    return;
  }
  if (!name || !formulaExpr) {
    Message.warning('请填写正式指标名称与公式');
    return;
  }
  promoteSaving.value = true;
  try {
    await dmpApi.saveMetric({
      metricCode: code,
      metricName: name,
      metricType: promoteForm.metricType,
      domainCode: currentDataset.value?.domain_code || 'trade',
      modelCode: olap.modelCode,
      aggType: promoteForm.aggType,
      formulaExpr,
      unit: promoteForm.unit.trim(),
      formatPattern: '#,##0.00',
      bizCaliber: promoteForm.bizCaliber.trim(),
      techOwner: 'data_team',
      bizOwner: 'biz_ops',
      status: 'published',
      changeLog: '自助分析画布一键沉淀为正式指标',
    });
    const dsRes = await dmpApi.listDatasets();
    datasets.value = dsRes.items || [];

    const oldCode = promoteForm.sourceCode;
    if (promoteForm.sourceIdx >= 0 && promoteForm.sourceIdx < olap.adHocMetrics.length) {
      olap.adHocMetrics.splice(promoteForm.sourceIdx, 1);
    } else {
      olap.adHocMetrics = olap.adHocMetrics.filter((item) => item.code !== oldCode);
    }
    if (!olap.metrics.includes(code)) {
      olap.metrics.push(code);
    }
    if (oldCode && oldCode !== code && olap.metricFormats[oldCode]) {
      const nextFormats = { ...olap.metricFormats, [code]: olap.metricFormats[oldCode] };
      delete nextFormats[oldCode];
      olap.metricFormats = nextFormats;
    }
    if (olap.orderBy === oldCode) {
      olap.orderBy = code;
    }
    promoteModalVisible.value = false;
    Message.success(`已沉淀为正式指标「${name}」并切换至指标架`);
    await runOlapQuery();
  } catch (e: any) {
    Message.error(e.message || '沉淀正式指标失败');
  } finally {
    promoteSaving.value = false;
  }
}

// 慢查询中止
let activeQueryAbort: AbortController | null = null;
let activeQueryTraceId = '';

async function cancelActiveQuery() {
  const traceId = activeQueryTraceId;
  activeQueryAbort?.abort();
  activeQueryAbort = null;
  if (traceId) {
    try {
      await dmpApi.cancelMetricQuery(traceId);
    } catch {
      // ignore
    }
  }
  loading.value = false;
  Message.info('已中止当前多维查询并释放执行资源');
}

async function runOlapQuery() {
  if (!olap.modelCode || (!olap.metrics.length && !olap.adHocMetrics.length)) {
    Message.warning('请先选择数据模型和至少一个指标');
    return;
  }
  if (activeQueryAbort) {
    activeQueryAbort.abort();
  }
  const controller = new AbortController();
  const traceId = `tr_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 6)}`;
  activeQueryAbort = controller;
  activeQueryTraceId = traceId;

  pushUndoSnapshot();
  loading.value = true;
  try {
    const headers = { ...buildRoleHeaders(), 'X-Trace-Id': traceId };
    const res = await dmpApi.queryMetrics(buildCurrentQueryPayload(), headers, controller.signal);
    if (activeQueryTraceId !== traceId) return;
    queryRows.value = res.rows || [];
    queryMeta.value = res.meta;
    if (!pivotData.value && resultTab.value === 'pivot') {
      resultTab.value = 'table';
    }
  } catch (e: any) {
    if (controller.signal.aborted) return;
    Message.error(e.message || '多维查询失败');
  } finally {
    if (activeQueryTraceId === traceId) {
      loading.value = false;
      activeQueryAbort = null;
      activeQueryTraceId = '';
    }
  }
}

// 底部分屏单元格明细穿透（无遮挡、可拖拽高度、点击其他单元格自动联动刷新）
const drillthroughState = reactive({
  visible: false,
  maximized: false,
  height: 290,
  loading: false,
  showSql: false,
  limit: 200,
  metricLabel: '',
  cellValue: undefined as number | undefined,
  contextTags: [] as Array<{ label: string; value: string }>,
  lastPayload: null as CellDrillthroughPayload | null,
  rows: [] as any[],
  meta: null as { rowCount: number; durationMs: number; compiledSql: string } | null,
});

const drillthroughColumns = computed(() =>
  drillthroughState.rows.length ? Object.keys(drillthroughState.rows[0]) : []
);

function startResizeDrillthrough(ev: MouseEvent) {
  const startY = ev.clientY;
  const startH = drillthroughState.height;
  drillthroughState.maximized = false;
  const onMove = (e: MouseEvent) => {
    const delta = startY - e.clientY;
    drillthroughState.height = Math.max(180, Math.min(560, startH + delta));
  };
  const onUp = () => {
    window.removeEventListener('mousemove', onMove);
    window.removeEventListener('mouseup', onUp);
  };
  window.addEventListener('mousemove', onMove);
  window.addEventListener('mouseup', onUp);
}

async function executeCellDrillthrough(payload: CellDrillthroughPayload) {
  drillthroughState.loading = true;
  drillthroughState.rows = [];
  drillthroughState.meta = null;
  try {
    const cellPredicates: Array<{ dim: string; op: FilterOperator; values?: string[] }> = [];
    payload.rowDimCodes.forEach((dim, idx) => {
      const v = payload.rowValues[idx];
      if (v === undefined) return;
      cellPredicates.push(
        v === '空' ? { dim, op: 'IS_NULL' } : { dim, op: 'EQ', values: [v] }
      );
    });
    payload.colDimCodes.forEach((dim, idx) => {
      const v = payload.colValues[idx];
      if (v === undefined) return;
      cellPredicates.push(
        v === '空' ? { dim, op: 'IS_NULL' } : { dim, op: 'EQ', values: [v] }
      );
    });

    const normalizedFilters = olap.filters.map((f) => ({
      dim: f.dim,
      op: f.op,
      value: f.value,
      values: normalizeFilterValues(f),
    }));
    const baseTree = buildFilterTree(normalizedFilters, olap.filterLogic);
    const children: any[] = [];
    if (baseTree) children.push(baseTree);
    for (const p of cellPredicates) children.push(p);
    const mergedTree = children.length === 1 ? children[0] : children.length > 1 ? { logic: 'AND', children } : undefined;

    const res = await dmpApi.drillthroughMetrics(
      {
        modelCode: olap.modelCode,
        startDate: olap.dateRangePreset ? undefined : olap.startDate || undefined,
        endDate: olap.dateRangePreset ? undefined : olap.endDate || undefined,
        dateRangePreset: olap.dateRangePreset || undefined,
        filterTree: mergedTree,
        limit: drillthroughState.limit,
      },
      buildRoleHeaders()
    );
    drillthroughState.rows = res.rows || [];
    drillthroughState.meta = res.meta || null;
  } catch (e: any) {
    Message.error(e.message || '明细穿透查询失败');
  } finally {
    drillthroughState.loading = false;
  }
}

function openCellDrillthrough(payload: CellDrillthroughPayload) {
  drillthroughState.lastPayload = payload;
  drillthroughState.metricLabel = metricNameMap.value[payload.metric] || payload.metric;
  drillthroughState.cellValue = payload.value;
  const tags: Array<{ label: string; value: string }> = [];
  payload.rowDimCodes.forEach((d, idx) => {
    tags.push({ label: dimNameMap.value[d] || d, value: payload.rowValues[idx] ?? '空' });
  });
  payload.colDimCodes.forEach((d, idx) => {
    tags.push({ label: dimNameMap.value[d] || d, value: payload.colValues[idx] ?? '空' });
  });
  drillthroughState.contextTags = tags;
  drillthroughState.showSql = false;
  drillthroughState.visible = true;
  executeCellDrillthrough(payload);
}

function onPivotCellSelect(payload: CellDrillthroughPayload) {
  // 若底部分屏已打开，单击其他单元格时自动静默刷新底部分屏明细，避免遮挡与重复点击
  if (drillthroughState.visible && (!isReadOnlyReport.value || publishOptions.allowDrillthrough)) {
    openCellDrillthrough(payload);
  }
}

const VIZ_TABLE_ITEMS: Array<{ id: 'pivot' | 'table'; tab: 'pivot' | 'table'; label: string; fullTitle: string }> = [
  { id: 'pivot', tab: 'pivot', label: '交叉表', fullTitle: '交叉透视表' },
  { id: 'table', tab: 'table', label: '明细表', fullTitle: '明细数据表' },
];

const VIZ_CHART_ITEMS: Array<{ kind: OlapChartKind; label: string; fullTitle: string }> = [
  { kind: 'bar', label: '柱状图', fullTitle: '柱状图' },
  { kind: 'bar_stack', label: '堆叠柱', fullTitle: '堆叠柱状图' },
  { kind: 'hbar', label: '条形图', fullTitle: '水平条形图' },
  { kind: 'line', label: '折线图', fullTitle: '折线图' },
  { kind: 'area', label: '面积图', fullTitle: '堆叠面积图' },
  { kind: 'donut', label: '环形图', fullTitle: '环形图' },
  { kind: 'combo', label: '组合图', fullTitle: '双轴柱折组合图' },
  { kind: 'scatter', label: '散点图', fullTitle: '散点相关性图' },
  { kind: 'funnel', label: '漏斗图', fullTitle: '转化漏斗图' },
  { kind: 'heatmap', label: '热力图', fullTitle: '二维矩阵热力图' },
];

const currentVizTitle = computed(() => {
  if (resultTab.value === 'pivot') return '交叉透视表';
  if (resultTab.value === 'table') return '明细数据表';
  return VIZ_CHART_ITEMS.find((i) => i.kind === chartKind.value)?.fullTitle || '多维图表';
});

function isVizActive(tab: 'pivot' | 'table' | 'chart', kind?: OlapChartKind): boolean {
  if (tab === 'chart') return resultTab.value === 'chart' && chartKind.value === kind;
  return resultTab.value === tab;
}

function selectVizTab(tab: 'pivot' | 'table' | 'chart', kind?: OlapChartKind) {
  resultTab.value = tab;
  if (tab === 'chart' && kind) {
    chartKind.value = kind;
  }
}

function onPivotSortChange(field: string, dir: 'ASC' | 'DESC' | '') {
  olap.orderBy = field || '';
  olap.orderDir = dir || 'DESC';
  scheduleAutoQuery();
}

function onPivotCellContextAction(action: CellContextActionType, payload: CellDrillthroughPayload) {
  if (action === 'drill') {
    const val = payload.rowValues[0];
    if (val) drillIntoValue(val);
    return;
  }
  if (action === 'include' || action === 'exclude') {
    const op: FilterOperator = action === 'include' ? 'EQ' : 'NE';
    const dim = payload.rowDimCodes[0];
    const val = payload.rowValues[0];
    if (!dim || !val) return;
    olap.filters.push({ dim, op, value: val, valEnd: '', values: val });
    Message.success(action === 'include' ? `已添加筛选：仅看 ${val}` : `已添加筛选：排除 ${val}`);
    runOlapQuery();
  }
}

function reloadDrillthrough() {
  if (drillthroughState.lastPayload) {
    executeCellDrillthrough(drillthroughState.lastPayload);
  }
}

function exportDrillthroughCsv() {
  if (!drillthroughState.rows.length) return;
  downloadCsv(drillthroughState.rows, `${olap.modelCode}_drillthrough.csv`);
  Message.success('已导出穿透明细 CSV');
}

function openSaveAppModal() {
  saveForm.name = reportMeta.name || `${currentDataset.value?.model_name || olap.modelCode} - 多维分析`;
  saveForm.description =
    reportMeta.description ||
    `维度：${[...olap.rowDims, ...olap.colDims].map((d) => dimNameMap.value[d] || d).join(' × ')}；指标：${olap.metrics.map((m) => metricNameMap.value[m] || m).join('、')}`;
  saveForm.chartType = pivotData.value ? 'pivot' : chartKind.value === 'line' ? 'line' : 'bar';
  saveModalVisible.value = true;
}

async function confirmSaveApp() {
  if (!saveForm.name.trim()) {
    Message.warning('请输入应用名称');
    return;
  }
  const appId = currentAppId.value || `app_${Date.now()}`;
  const app: SavedDataApp = {
    id: appId,
    shortCode: currentShortCode.value || undefined,
    name: saveForm.name.trim(),
    description: saveForm.description.trim(),
    chartType: saveForm.chartType,
    modelCode: olap.modelCode,
    rowDims: [...olap.rowDims],
    colDims: [...olap.colDims],
    metrics: [...olap.metrics],
    adHocMetrics: [...olap.adHocMetrics],
    metricFormats: JSON.parse(JSON.stringify(olap.metricFormats)),
    publishMode: 'DRAFT',
    filterLogic: olap.filterLogic,
    filters: olap.filters.map((f) => ({
      dim: f.dim,
      op: f.op,
      value: f.value,
      values: normalizeFilterValues(f),
    })),
    having: olap.having.filter((h) => h.metric && h.value !== undefined) as any,
    startDate: olap.startDate,
    endDate: olap.endDate,
    dateRangePreset: olap.dateRangePreset || '',
    timeGranularity: olap.timeGranularity || '',
    compareType: olap.compareType || '',
    orderBy: olap.orderBy || '',
    orderDir: olap.orderDir || 'DESC',
    limit: olap.limit,
    updatedAt: new Date().toISOString().slice(0, 10),
  };
  await saveDataAppRemote(dmpApi, app);
  currentAppId.value = appId;
  reportMeta.name = app.name;
  reportMeta.description = app.description;
  saveModalVisible.value = false;
  Message.success('已持久化保存草稿至服务端「数据看板」');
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
    const headers: Record<string, string> = { 'Content-Type': 'application/json', ...buildRoleHeaders() };
    const streamPayload = { ...buildCurrentQueryPayload(), pivotTotalMode: undefined };
    const resp = await fetch('/api/v1/metrics/query/stream?format=csv', {
      method: 'POST',
      headers,
      body: JSON.stringify(streamPayload),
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

async function copyCompiledSql() {
  if (!queryMeta.value?.compiledSql) return;
  await navigator.clipboard.writeText(queryMeta.value.compiledSql);
  Message.success('已复制编译 SQL');
}

function applyInitialApp(app: SavedDataApp) {
  mode.value = 'olap';
  const asReadOnly = app.publishMode === 'PUBLISHED';
  applyRestoredState(app, { asReadOnlyReport: asReadOnly });
  if (!asReadOnly) {
    currentAppId.value = app.id || '';
    currentShortCode.value = app.shortCode || '';
    reportMeta.name = app.name || '';
    reportMeta.description = app.description || '';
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
  window.addEventListener('keydown', onGlobalKeydown);
  try {
    const [dsRes, srcRes] = await Promise.all([dmpApi.listDatasets(), dmpApi.listDatasources()]);
    datasets.value = dsRes.items || [];
    datasources.value = srcRes.items || [];
    const restored = props.allowHashRestore !== false ? await tryRestoreFromHash() : false;
    if (!restored && props.initialApp) {
      applyInitialApp(props.initialApp);
    } else if (!restored && datasets.value.length && !datasets.value.some((d) => d.model_code === olap.modelCode)) {
      olap.modelCode = datasets.value[0].model_code;
    }
    await runOlapQuery();
  } catch (e: any) {
    Message.error(e.message || '加载语义模型目录失败');
  }
});

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onGlobalKeydown);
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
.report-viewer-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  margin-bottom: 10px;
  flex-wrap: wrap;
  gap: 10px;
  border-left: 4px solid #00b42a;
}
.rv-title-area {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.rv-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.rv-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--dmp-text);
}
.rv-desc {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
}
.report-viewer-filters {
  padding: 10px 16px;
  margin-bottom: 10px;
}
.olap-layout {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}
.olap-sidebar {
  width: 244px;
  flex-shrink: 0;
  padding: 14px;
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
.dim-folder-group {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.dim-folder-header {
  display: flex;
  align-items: center;
  gap: 5px;
  width: 100%;
  padding: 4px 6px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--dmp-text-secondary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  text-align: left;
  transition: background 0.12s ease, color 0.12s ease;
}
.dim-folder-header:hover {
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text);
}
.dim-folder-caret {
  width: 10px;
  font-size: 11px;
  opacity: 0.7;
  flex-shrink: 0;
}
.dim-folder-name {
  flex: 1;
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.dim-folder-count {
  font-size: 10.5px;
  font-weight: 500;
  opacity: 0.65;
}
.dim-folder-items {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding-left: 8px;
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
  opacity: 0;
  max-width: 0;
  overflow: hidden;
  transition: opacity 0.15s ease, max-width 0.15s ease;
}
.field-item:hover .field-actions,
.field-item.active .field-actions {
  opacity: 1;
  max-width: 96px;
}
.mini-chip-btn {
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
  color: var(--dmp-text-secondary);
  font-size: 12px;
  height: 24px;
  min-width: 26px;
  padding: 0 7px;
  border-radius: 5px;
  cursor: pointer;
  line-height: 22px;
  transition: border-color 0.12s ease, background 0.12s ease, color 0.12s ease;
}
.mini-chip-btn:hover {
  border-color: #2563eb;
  color: #2563eb;
}
.mini-chip-btn.on {
  background: #2563eb;
  border-color: #2563eb;
  color: #fff;
}
.mini-chip-btn.col-btn.on {
  background: #6d28d9;
  border-color: #6d28d9;
  color: #fff;
}
.olap-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.ctrl-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.ctrl-label {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
}
.result-card {
  padding: 14px 18px;
  min-height: 540px;
  display: flex;
  flex-direction: column;
}
.canvas-view-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding-bottom: 10px;
  margin-bottom: 12px;
  border-bottom: 1px solid var(--dmp-border);
}
.canvas-view-heading {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.canvas-view-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: #2563eb;
  flex-shrink: 0;
}
.canvas-view-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
}
.canvas-view-model {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
}

/* 右侧 Quick BI / FineBI 风格可视化切换栏 */
.olap-viz-rail {
  width: 162px;
  flex-shrink: 0;
  padding: 12px 10px;
  position: sticky;
  top: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  transition: width 0.18s ease, padding 0.18s ease;
}
.olap-viz-rail.collapsed {
  width: 54px;
  padding: 10px 7px;
  align-items: center;
}
.viz-rail-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 0 2px;
}
.olap-viz-rail.collapsed .viz-rail-header {
  justify-content: center;
  padding: 0;
}
.viz-rail-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--dmp-text);
  letter-spacing: 0.01em;
}
.viz-rail-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  padding: 0;
  border: 1px solid var(--dmp-border);
  border-radius: 6px;
  background: var(--dmp-surface, #ffffff);
  color: var(--dmp-text-secondary);
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease, background 0.15s ease;
}
.viz-rail-toggle:hover {
  border-color: #2563eb;
  color: #2563eb;
  background: rgba(37, 99, 235, 0.05);
}
.viz-rail-toggle svg {
  width: 14px;
  height: 14px;
}
.viz-rail-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 100%;
}
.viz-rail-group-label {
  font-size: 11px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  padding: 0 2px;
}
.viz-rail-divider {
  height: 1px;
  width: 100%;
  background: var(--dmp-border);
}
.viz-rail-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px;
}
.olap-viz-rail.collapsed .viz-rail-grid {
  grid-template-columns: 1fr;
  justify-items: center;
}
.viz-tile {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 56px;
  padding: 6px 4px;
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  background: var(--dmp-surface-subtle, #f8fafc);
  color: var(--dmp-text-secondary);
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, color 0.15s ease, box-shadow 0.15s ease;
}
.olap-viz-rail.collapsed .viz-tile {
  width: 38px;
  height: 38px;
  padding: 0;
}
.viz-tile:hover {
  border-color: rgba(37, 99, 235, 0.45);
  background: var(--dmp-surface, #ffffff);
  color: var(--dmp-text);
}
.viz-tile.active {
  border-color: #2563eb;
  background: #eff6ff;
  color: #2563eb;
  font-weight: 600;
  box-shadow: 0 1px 3px rgba(37, 99, 235, 0.12);
}
.viz-tile-icon {
  width: 18px;
  height: 18px;
  flex-shrink: 0;
}
.viz-tile-label {
  font-size: 11.5px;
  line-height: 1.15;
  white-space: nowrap;
}
.query-meta-quiet {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
  font-variant-numeric: tabular-nums;
}
.meta-dot {
  opacity: 0.45;
}
.meta-cache {
  color: #2563eb;
  font-weight: 500;
}
.meta-pruned {
  color: #0f766e;
  font-weight: 500;
}
.meta-warn {
  color: #d97706;
  font-weight: 600;
  cursor: pointer;
}
.pivot-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
  flex-wrap: wrap;
  gap: 8px;
}
.drillthrough-split-pane {
  margin-top: 10px;
  border: 1px solid rgba(22, 93, 255, 0.35);
  border-radius: 8px;
  background: var(--dmp-surface);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  box-shadow: 0 -2px 12px rgba(15, 23, 42, 0.06);
}
.dt-resize-handle {
  height: 10px;
  cursor: row-resize;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(22, 93, 255, 0.05);
  border-bottom: 1px solid var(--dmp-border);
  flex-shrink: 0;
}
.dt-resize-grip {
  width: 36px;
  height: 3px;
  border-radius: 99px;
  background: rgba(22, 93, 255, 0.35);
}
.dt-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 6px 12px;
  background: var(--dmp-surface-subtle);
  border-bottom: 1px solid var(--dmp-border);
  flex-shrink: 0;
}
.dt-title {
  font-size: 12.5px;
  font-weight: 700;
  color: #165dff;
}
.dt-body {
  flex: 1;
  min-height: 0;
  padding: 8px 10px;
  overflow: auto;
}
.debug-section-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--dmp-text);
  margin-bottom: 10px;
}
.debug-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
}
</style>
