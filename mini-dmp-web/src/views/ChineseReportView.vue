<template>
  <div class="cr-shell">
    <!-- ==================== 发布态只读模式 (#/reports?r=shortCode) ==================== -->
    <template v-if="publishedShortCode">
      <div class="cr-pub-header no-print">
        <div class="cr-pub-left">
          <a-tag color="green" size="small">发布态只读 v{{ pubMeta?.publishedVersion || 1 }}</a-tag>
          <span class="cr-pub-title">{{ pubMeta?.name || '电子表格' }}</span>
          <span v-if="pubMeta?.orgName" class="cr-pub-sub">{{ pubMeta.orgName }}</span>
        </div>
        <a-space>
          <a-button size="small" :loading="exporting" @click="handleExportXlsx">
            <template #icon><icon-download /></template>
            导出 .xlsx
          </a-button>
          <a-button size="small" :loading="exportingPdf" @click="handleExportPdf">
            <template #icon><icon-file-pdf /></template>
            导出 PDF
          </a-button>
          <a-button size="small" @click="exportDrawerVisible = true">
            <template #icon><icon-cloud-download /></template>
            异步导出
          </a-button>
          <a-button size="small" @click="handlePrint">
            <template #icon><icon-printer /></template>
            打印
          </a-button>
          <a-button size="small" type="text" @click="exitPublishedMode">返回工作台</a-button>
        </a-space>
      </div>

      <ReportParamBar
        class="no-print"
        :params="pubMeta?.params || []"
        v-model="queryParams"
        v-model:viewer-role="viewerRole"
        :loading="rendering"
        @query="() => runServerRender(1)"
      />

      <div class="cr-preview-card">
        <div class="cr-paper">
          <div v-if="resolvedWatermark" class="cr-watermark" aria-hidden="true">{{ resolvedWatermark }}</div>
          <div class="cr-paper-meta">
            <span><strong>填报机构：</strong>{{ pubMeta?.orgName || '-' }}</span>
            <span><strong>版本：</strong>v{{ pubMeta?.publishedVersion || 1 }}</span>
            <span><strong>查看角色：</strong>{{ viewerRoleLabel }}</span>
          </div>

          <a-alert v-if="renderPage?.truncated" type="warning" style="margin-bottom: 10px" show-icon>
            数据量触发服务端安全上限（50,000 行），已自动截断，请通过上方参数缩小查询范围。
          </a-alert>

          <a-spin :loading="rendering" style="width: 100%">
            <div class="cr-preview-table-wrap">
              <table class="cr-table">
                <tbody>
                  <tr v-for="(row, rIdx) in renderPage?.rows || []" :key="rIdx">
                    <template v-for="(cell, cIdx) in row" :key="cIdx">
                      <td
                        v-if="!cell.hidden"
                        :rowspan="cell.rowSpan"
                        :colspan="cell.colSpan"
                        :class="[
                          'cr-td',
                          cell.alertClass,
                          cell.style?.diagonal ? 'is-diagonal' : '',
                        ]"
                        :style="cellInlineStyle(cell)"
                      >
                        <template v-if="cell.style?.diagonal">
                          <div class="diag-top-right">{{ cell.widgetData?.topRight || diagParts(cell.text)[1] }}</div>
                          <div class="diag-bottom-left">{{ cell.widgetData?.bottomLeft || diagParts(cell.text)[0] }}</div>
                        </template>
                        <template v-else-if="cell.widgetData?.type === 'DRILL_LINK'">
                          <a
                            class="cr-drill-link"
                            :title="cell.widgetData.tooltip || '点击下钻明细'"
                            href="javascript:void(0)"
                            @click="handleDrillClick(cell.widgetData)"
                          >
                            {{ cell.text }} <span class="cr-drill-arrow">↗</span>
                          </a>
                        </template>
                        <template v-else-if="cell.widgetData?.type === 'SPARKLINE'">
                          <div class="cr-spark-wrap">
                            <svg class="cr-spark-svg" viewBox="0 0 100 14" preserveAspectRatio="none">
                              <rect x="0" y="3" width="100" height="8" rx="4" fill="#f2f3f5" />
                              <rect
                                x="0"
                                y="3"
                                :width="Math.max(2, Number(cell.widgetData.ratio || 0))"
                                height="8"
                                rx="4"
                                :fill="cell.widgetData.barColor || '#165dff'"
                              />
                            </svg>
                            <span class="cr-spark-val">{{ cell.text }}</span>
                          </div>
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
            <span>
              服务端渲染 · 共 {{ renderPage?.totalRows || 0 }} 行 × {{ renderPage?.totalCols || 0 }} 列 ·
              耗时 {{ renderPage?.durationMs || 0 }}ms · Trace: {{ renderPage?.traceId || '-' }}
            </span>
            <a-pagination
              v-if="(renderPage?.totalPages || 1) > 1"
              class="no-print"
              size="small"
              :total="renderPage?.totalRows || 0"
              :page-size="renderPage?.pageSize || 100"
              :current="renderPage?.pageNo || 1"
              @change="(p: number) => runServerRender(p)"
            />
          </div>

          <!-- M4 发布态底部多 Sheet 切换条 -->
          <div v-if="previewSheetTabs.length > 1" class="cr-sheet-bar no-print">
            <button
              v-for="tab in previewSheetTabs"
              :key="tab.sheetId"
              :class="['cr-sheet-tab', activeSheetIndex === tab.index ? 'is-active' : '']"
              @click="switchPreviewSheet(tab.index)"
            >
              {{ tab.name }}
            </button>
          </div>
        </div>
      </div>
    </template>

    <!-- ==================== 设计态 / 预览态工作台 ==================== -->
    <template v-else>
      <a-alert
        v-if="legacyTemplatesCount > 0"
        type="info"
        class="no-print"
        closable
      >
        检测到浏览器本地存在 {{ legacyTemplatesCount }} 张旧版报表模板，可一键迁移至服务端持久化存储。
        <template #action>
          <a-button size="mini" type="primary" :loading="migrating" @click="migrateLegacyTemplates">
            一键迁移至服务端
          </a-button>
        </template>
      </a-alert>

      <!-- ==================== 电子表格列表目录页 ==================== -->
      <template v-if="pageMode === 'list'">
        <div class="cr-list-header no-print">
          <div class="cr-list-header-left">
            <span class="cr-list-title">电子表格</span>
            <span class="cr-list-stats">
              共 {{ reportList.length }} 张 · 已发布 {{ publishedReportCount }} · 草稿 {{ draftReportCount }}
            </span>
          </div>
          <a-space size="small" wrap>
            <a-input-search
              v-model="listKeyword"
              size="small"
              allow-clear
              placeholder="搜索报表名称、填报机构或说明..."
              style="width: 230px"
            />
            <a-select v-model="listStatusFilter" size="small" style="width: 108px">
              <a-option value="ALL">全部状态</a-option>
              <a-option value="PUBLISHED">已发布</a-option>
              <a-option value="DRAFT">草稿</a-option>
            </a-select>
            <a-radio-group v-model="listViewMode" type="button" size="small">
              <a-radio value="card">卡片</a-radio>
              <a-radio value="table">列表</a-radio>
            </a-radio-group>
            <a-button size="small" type="primary" @click="createNewTemplate">
              <template #icon><icon-plus /></template>
              新建报表
            </a-button>
          </a-space>
        </div>

        <a-spin :loading="listLoading" style="width: 100%">
          <div v-if="!filteredReportList.length" class="cr-list-empty">
            <a-empty description="暂无符合条件的电子表格">
              <a-button type="primary" size="small" @click="createNewTemplate">新建报表</a-button>
            </a-empty>
          </div>

          <!-- 卡片视图 -->
          <div v-else-if="listViewMode === 'card'" class="cr-list-grid">
            <div
              v-for="rpt in filteredReportList"
              :key="rpt.reportId"
              class="cr-report-card"
              @click="openReportFromList(rpt, 'preview')"
            >
              <div class="cr-card-head">
                <div class="cr-card-title-row">
                  <span class="cr-card-name" :title="rpt.name">{{ rpt.name }}</span>
                  <a-tag v-if="rpt.builtin" size="small" bordered>内置</a-tag>
                </div>
                <a-tag v-if="rpt.status === 'PUBLISHED'" color="green" size="small" bordered>
                  已发布 v{{ rpt.publishedVersion || 1 }}
                </a-tag>
                <a-tag v-else size="small" bordered>草稿 v{{ rpt.draftVersion || 1 }}</a-tag>
              </div>
              <div class="cr-card-desc">{{ rpt.description || '支持中国式复杂表头、多 Sheet 跨表公式与 XLSX/PDF 导出' }}</div>
              <div class="cr-card-meta">
                <span class="cr-meta-chip">{{ rpt.orgName || 'mini-dmp 经营分析中心' }}</span>
                <span v-if="rpt.shortCode" class="cr-meta-chip">短链 #{{ rpt.shortCode }}</span>
                <span v-if="rpt.updatedAt" class="cr-meta-time">{{ formatReportTime(rpt.updatedAt) }}</span>
              </div>
              <div class="cr-card-actions" @click.stop>
                <a-space size="mini">
                  <a-button size="mini" type="primary" @click="openReportFromList(rpt, 'preview')">预览</a-button>
                  <a-button size="mini" @click="openReportFromList(rpt, 'design')">设计</a-button>
                  <a-button size="mini" @click="openPublishFromList(rpt)">分享</a-button>
                  <a-button size="mini" @click="openSubscribeFromList(rpt)">订阅</a-button>
                  <a-popconfirm
                    v-if="!rpt.builtin"
                    content="确定删除该电子表格吗？"
                    @ok="deleteReportFromList(rpt)"
                  >
                    <a-button size="mini" type="text" status="danger">删除</a-button>
                  </a-popconfirm>
                </a-space>
              </div>
            </div>
          </div>

          <!-- 列表视图 -->
          <div v-else class="cr-list-table-card">
            <a-table
              :data="filteredReportList"
              :pagination="false"
              size="small"
              :bordered="{ wrapper: false, cell: false }"
            >
              <template #columns>
                <a-table-column title="报表名称" :width="250">
                  <template #cell="{ record }">
                    <a class="cr-table-link" @click="openReportFromList(record, 'preview')">{{ record.name }}</a>
                    <a-tag v-if="record.builtin" size="small" bordered style="margin-left: 6px">内置</a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="状态 / 版本" :width="130">
                  <template #cell="{ record }">
                    <a-tag v-if="record.status === 'PUBLISHED'" color="green" size="small" bordered>
                      已发布 v{{ record.publishedVersion || 1 }}
                    </a-tag>
                    <a-tag v-else size="small" bordered>草稿 v{{ record.draftVersion || 1 }}</a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="填报机构" :width="180">
                  <template #cell="{ record }">
                    <span class="cr-table-muted">{{ record.orgName || '-' }}</span>
                  </template>
                </a-table-column>
                <a-table-column title="短链" :width="110">
                  <template #cell="{ record }">
                    <span class="cr-table-muted">{{ record.shortCode ? `#${record.shortCode}` : '-' }}</span>
                  </template>
                </a-table-column>
                <a-table-column title="更新时间" :width="140">
                  <template #cell="{ record }">
                    <span class="cr-table-muted">{{ formatReportTime(record.updatedAt) }}</span>
                  </template>
                </a-table-column>
                <a-table-column title="操作" :width="240" align="right">
                  <template #cell="{ record }">
                    <a-space size="mini">
                      <a-button size="mini" type="text" @click="openReportFromList(record, 'preview')">预览</a-button>
                      <a-button size="mini" type="text" @click="openReportFromList(record, 'design')">设计</a-button>
                      <a-button size="mini" type="text" @click="openPublishFromList(record)">分享</a-button>
                      <a-button size="mini" type="text" @click="openSubscribeFromList(record)">订阅</a-button>
                      <a-popconfirm
                        v-if="!record.builtin"
                        content="确定删除该电子表格吗？"
                        @ok="deleteReportFromList(record)"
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
      </template>

      <!-- ==================== 电子表格工作台（预览态 / 设计态） ==================== -->
      <template v-else>
      <!-- 顶部工作条（收口为 5 组核心动作，低频导出与治理收归下拉菜单） -->
      <div class="cr-topbar no-print">
        <div class="cr-topbar-left">
          <a-button size="small" @click="backToReportList">← 返回列表</a-button>
          <a-select
            :model-value="activeReportId"
            size="small"
            style="width: 240px"
            placeholder="选择报表模板"
            @change="onSelectReport"
          >
            <a-option v-for="t in reportList" :key="t.reportId" :value="t.reportId">
              {{ t.name }}
              <a-tag v-if="t.status === 'PUBLISHED'" color="green" size="small" style="margin-left: 6px">
                v{{ t.publishedVersion }}
              </a-tag>
              <a-tag v-else color="gray" size="small" style="margin-left: 6px">草稿</a-tag>
            </a-option>
          </a-select>
          <a-button size="small" @click="createNewTemplate">
            <template #icon><icon-plus /></template>
            新建
          </a-button>
          <a-radio-group v-model="viewMode" type="button" size="small" @change="onViewModeChange">
            <a-radio value="preview">
              <icon-eye /> 预览态
            </a-radio>
            <a-radio value="design">
              <icon-edit /> 设计态
            </a-radio>
          </a-radio-group>
        </div>

        <a-space size="small">
          <span v-if="viewMode === 'design'" class="cr-save-status" :class="{ 'is-dirty': hasUnsavedChanges }">
            <span class="cr-save-dot" />
            {{ hasUnsavedChanges ? '未保存更改' : '已保存' }}
          </span>
          <a-button size="small" type="primary" :loading="saving" title="保存草稿 (⌘S / Ctrl+S)" @click="saveCurrentDraft">
            <template #icon><icon-save /></template>
            保存草稿
          </a-button>
          <a-button size="small" status="success" @click="publishModalVisible = true">
            <template #icon><icon-share-alt /></template>
            发布 / 分享
          </a-button>
          <a-dropdown trigger="click">
            <a-button size="small" :loading="exporting || exportingPdf">
              <template #icon><icon-download /></template>
              导出与打印 ▾
            </a-button>
            <template #content>
              <a-doption @click="handleExportXlsx">导出 Excel (.xlsx)</a-doption>
              <a-doption @click="handleExportPdf">导出分页 PDF（含水印）</a-doption>
              <a-doption @click="exportDrawerVisible = true">异步大表导出任务中心</a-doption>
              <a-doption @click="handlePrint">打印当前报表</a-doption>
            </template>
          </a-dropdown>
          <a-dropdown trigger="click">
            <a-button size="small">更多 ▾</a-button>
            <template #content>
              <a-doption @click="subscriptionDrawerVisible = true">定时推送订阅</a-doption>
              <a-doption @click="auditDrawerVisible = true">审计日志与 SPI 插件</a-doption>
              <a-doption
                v-if="activeDetail && !activeDetail.builtin"
                style="color: rgb(var(--danger-6))"
                @click="deleteCurrentReport"
              >
                删除当前报表
              </a-doption>
            </template>
          </a-dropdown>
        </a-space>
      </div>

      <!-- 顶部动态参数查询条（仅预览态展示，设计态释放画布纵向空间） -->
      <ReportParamBar
        v-if="activeSpec && viewMode === 'preview'"
        class="no-print"
        :params="activeSpec.params || []"
        v-model="queryParams"
        v-model:viewer-role="viewerRole"
        :loading="rendering"
        @query="() => runServerRender(1)"
      />

      <!-- 预览态：服务端展开与分页渲染 -->
      <div v-if="viewMode === 'preview'" class="cr-preview-card">
        <div class="cr-paper">
          <div v-if="resolvedWatermark" class="cr-watermark" aria-hidden="true">{{ resolvedWatermark }}</div>
          <div class="cr-paper-meta">
            <span><strong>填报机构：</strong>{{ activeSpec?.meta?.orgName || activeDetail?.orgName || '-' }}</span>
            <span><strong>统计周期：</strong>{{ activeSpec?.meta?.periodLabel || '-' }}</span>
            <span><strong>权限角色：</strong>{{ viewerRoleLabel }}</span>
          </div>

          <a-alert v-if="renderPage?.truncated" type="warning" style="margin-bottom: 10px" show-icon>
            数据量触发服务端安全上限（50,000 行），已自动截断。
          </a-alert>

          <a-spin :loading="rendering" style="width: 100%">
            <div class="cr-preview-table-wrap">
              <table class="cr-table">
                <tbody>
                  <tr v-for="(row, rIdx) in renderPage?.rows || []" :key="rIdx">
                    <template v-for="(cell, cIdx) in row" :key="cIdx">
                      <td
                        v-if="!cell.hidden"
                        :rowspan="cell.rowSpan"
                        :colspan="cell.colSpan"
                        :class="[
                          'cr-td',
                          cell.alertClass,
                          cell.style?.diagonal ? 'is-diagonal' : '',
                        ]"
                        :style="cellInlineStyle(cell)"
                      >
                        <template v-if="cell.style?.diagonal">
                          <div class="diag-top-right">{{ cell.widgetData?.topRight || diagParts(cell.text)[1] }}</div>
                          <div class="diag-bottom-left">{{ cell.widgetData?.bottomLeft || diagParts(cell.text)[0] }}</div>
                        </template>
                        <template v-else-if="cell.widgetData?.type === 'DRILL_LINK'">
                          <a
                            class="cr-drill-link"
                            :title="cell.widgetData.tooltip || '点击下钻明细'"
                            href="javascript:void(0)"
                            @click="handleDrillClick(cell.widgetData)"
                          >
                            {{ cell.text }} <span class="cr-drill-arrow">↗</span>
                          </a>
                        </template>
                        <template v-else-if="cell.widgetData?.type === 'SPARKLINE'">
                          <div class="cr-spark-wrap">
                            <svg class="cr-spark-svg" viewBox="0 0 100 14" preserveAspectRatio="none">
                              <rect x="0" y="3" width="100" height="8" rx="4" fill="#f2f3f5" />
                              <rect
                                x="0"
                                y="3"
                                :width="Math.max(2, Number(cell.widgetData.ratio || 0))"
                                height="8"
                                rx="4"
                                :fill="cell.widgetData.barColor || '#165dff'"
                              />
                            </svg>
                            <span class="cr-spark-val">{{ cell.text }}</span>
                          </div>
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
            <span>
              服务端渲染 · 共 {{ renderPage?.totalRows || 0 }} 行 × {{ renderPage?.totalCols || 0 }} 列 ·
              耗时 {{ renderPage?.durationMs || 0 }}ms · 支持多 Sheet 跨表公式、显式父格、超链下钻及 XLSX/PDF 导出
            </span>
            <a-pagination
              v-if="(renderPage?.totalPages || 1) > 1"
              class="no-print"
              size="small"
              :total="renderPage?.totalRows || 0"
              :page-size="renderPage?.pageSize || 100"
              :current="renderPage?.pageNo || 1"
              @change="(p: number) => runServerRender(p)"
            />
          </div>

          <!-- M4 预览态底部多 Sheet 切换条 -->
          <div v-if="previewSheetTabs.length > 1" class="cr-sheet-bar no-print">
            <button
              v-for="tab in previewSheetTabs"
              :key="tab.sheetId"
              :class="['cr-sheet-tab', activeSheetIndex === tab.index ? 'is-active' : '']"
              @click="switchPreviewSheet(tab.index)"
            >
              {{ tab.name }}
            </button>
          </div>
        </div>
      </div>

      <!-- 设计态：左侧字段拖拽面板 + NativeGridAdapter 画布 + 底部多 Sheet 标签栏 + 右侧属性面板 -->
      <div v-else-if="activeSpec && activeSheet" class="cr-designer no-print">
        <DatasetFieldPalette
          :datasets="activeSpec.datasets"
          @quick-insert="handleQuickInsertField"
          @open-config="datasetModalVisible = true"
        />

        <div class="cr-designer-main">
          <!-- 样式、撤销重做与网格工具栏 -->
          <div class="cr-design-toolbar">
            <a-space size="mini" wrap>
              <a-tooltip content="撤销 (Ctrl+Z / Cmd+Z)">
                <a-button size="mini" :disabled="!history.canUndo.value" @click="handleUndo">
                  <template #icon><icon-undo /></template>
                  撤销
                </a-button>
              </a-tooltip>
              <a-tooltip content="重做 (Ctrl+Y / Cmd+Shift+Z)">
                <a-button size="mini" :disabled="!history.canRedo.value" @click="handleRedo">
                  <template #icon><icon-redo /></template>
                  重做
                </a-button>
              </a-tooltip>
              <a-divider direction="vertical" />
              <a-button size="mini" @click="mergeSelection">合并</a-button>
              <a-button size="mini" @click="splitSelection">拆分</a-button>
              <a-divider direction="vertical" />
              <a-button size="mini" :type="selectedCell?.style?.bold ? 'primary' : 'secondary'" @click="toggleBold">
                <b>B</b>
              </a-button>
              <a-radio-group
                :model-value="selectedCell?.style?.align || 'left'"
                type="button"
                size="mini"
                @change="setAlign"
              >
                <a-radio value="left">左</a-radio>
                <a-radio value="center">中</a-radio>
                <a-radio value="right">右</a-radio>
              </a-radio-group>
              <a-select
                :model-value="selectedCell?.style?.format || 'general'"
                size="mini"
                style="width: 96px"
                @change="setFormat"
              >
                <a-option value="general">常规</a-option>
                <a-option value="number">千分位</a-option>
                <a-option value="currency">货币 ¥</a-option>
                <a-option value="percent">百分比 %</a-option>
              </a-select>
              <a-divider direction="vertical" />
              <span class="cr-swatch-group">
                <button
                  v-for="bg in bgSwatches"
                  :key="bg"
                  class="cr-swatch"
                  :style="{ background: bg || '#ffffff' }"
                  :title="bg || '无底色'"
                  @click="setBg(bg)"
                />
              </span>
              <a-divider direction="vertical" />
              <a-button size="mini" @click="addRow">+ 行</a-button>
              <a-button size="mini" @click="addCol">+ 列</a-button>
              <a-tooltip content="清空选中单元格内容 (Delete)">
                <a-button size="mini" @click="clearSelectedCells">清空</a-button>
              </a-tooltip>
            </a-space>
          </div>

          <!-- 公式栏 (fx) -->
          <div class="cr-formula-bar">
            <span class="cr-cell-badge">{{ cellRefLabel(selStart.r, selStart.c) }}</span>
            <span class="cr-fx-icon">fx</span>
            <a-input
              ref="formulaInputRef"
              v-model="formulaInput"
              size="small"
              placeholder="输入文本、字段 ${ds1.field}、区间 =SUM(B4:E4) 或层次坐标环比 =SAFE_DIV(C3 - C3[A3:-1], C3[A3:-1])"
              @change="commitFormulaInput"
              @press-enter="commitFormulaInput"
            />
          </div>

          <!-- M2/M4 可插拔网格画布适配器（支持字段拖拽放置、右键插删行列、拖拽列宽、父格高亮） -->
          <NativeGridAdapter
            :sheet="activeSheet"
            v-model:sel-start="selStart"
            v-model:sel-end="selEnd"
            @select-change="syncFormulaBar"
            @focus-formula="focusFormulaInput"
            @mutated="onSpecMutated"
            @merge="mergeSelection"
            @split="splitSelection"
            @drop-field="handleDropField"
          />

          <!-- M4 Excel 风格底部多 Sheet 标签栏 -->
          <div class="cr-sheet-bar">
            <div
              v-for="(sh, idx) in activeSpec.sheets"
              :key="sh.sheetId || idx"
              :class="['cr-sheet-tab', activeSheetIndex === idx ? 'is-active' : '']"
              @click="switchDesignSheet(idx)"
              @dblclick.stop="startRenameSheet(idx)"
            >
              <input
                v-if="renamingSheetIdx === idx"
                v-model="renamingSheetName"
                class="cr-sheet-rename-input"
                autofocus
                @click.stop
                @blur="commitRenameSheet(idx)"
                @keyup.enter="commitRenameSheet(idx)"
                @keyup.esc="renamingSheetIdx = -1"
              />
              <span v-else>{{ sh.name || `Sheet${idx + 1}` }}</span>
              <span
                v-if="activeSpec.sheets.length > 1 && renamingSheetIdx !== idx"
                class="cr-sheet-close"
                title="删除此 Sheet"
                @click.stop="deleteSheet(idx)"
              >×</span>
            </div>
            <button class="cr-sheet-add" title="新增空白 Sheet" @click="addSheet">+ 新增 Sheet</button>
          </div>

          <div class="cr-design-hint">
            提示：从左侧拖入字段可自动配置展开/聚合与表头；框选多个单元格可批量设置加粗/对齐/格式/底色；双击底部 Sheet 标签可重命名。
          </div>
        </div>

        <!-- 右侧属性面板 -->
        <div class="cr-inspector">
          <a-tabs v-model:active-key="inspectorTab" size="small">
            <a-tab-pane key="cell" title="单元格">
              <a-collapse :default-active-key="['basic', 'parent']" :bordered="false" class="cr-prop-collapse">
                <a-collapse-item key="basic" header="基础与扩展">
                  <div class="cr-prop-form">
                    <div class="cr-prop-item">
                      <div class="cr-prop-label">扩展方向</div>
                      <a-radio-group
                        :model-value="selectedCell?.expand || 'NONE'"
                        type="button"
                        size="small"
                        @change="setExpand"
                      >
                        <a-radio value="NONE">不扩展</a-radio>
                        <a-radio value="DOWN">纵向 ↓</a-radio>
                        <a-radio value="RIGHT">横向 →</a-radio>
                      </a-radio-group>
                    </div>
                    <div class="cr-prop-item">
                      <div class="cr-prop-label">数据聚合方式</div>
                      <a-select
                        :model-value="selectedCell?.agg || 'SUM'"
                        size="small"
                        @change="setAgg"
                      >
                        <a-option value="SUM">求和 (SUM)</a-option>
                        <a-option value="AVG">均值 (AVG)</a-option>
                        <a-option value="COUNT">计数 (COUNT)</a-option>
                        <a-option value="MAX">最大值 (MAX)</a-option>
                        <a-option value="MIN">最小值 (MIN)</a-option>
                        <a-option value="FIRST">首值 (FIRST)</a-option>
                      </a-select>
                    </div>
                    <div class="cr-prop-item cr-prop-row">
                      <span class="cr-prop-label">纵向相邻同名合并</span>
                      <a-switch :model-value="!!selectedCell?.mergeSame" size="small" @change="setMergeSame" />
                    </div>
                    <div class="cr-prop-item cr-prop-row">
                      <span class="cr-prop-label">斜线表头（用 \ 分隔）</span>
                      <a-switch :model-value="!!selectedCell?.style?.diagonal" size="small" @change="setDiagonal" />
                    </div>
                  </div>
                </a-collapse-item>

                <a-collapse-item key="parent" header="父格、公式与跨表关联">
                  <div class="cr-prop-form">
                    <div class="cr-prop-item">
                      <div class="cr-prop-label">左父格 (leftParent)</div>
                      <div class="cr-parent-row">
                        <a-select
                          :model-value="selectedCell?.leftParent?.mode || 'AUTO'"
                          size="small"
                          style="width: 125px"
                          @change="(v: any) => setParentMode('leftParent', v)"
                        >
                          <a-option value="AUTO">自动 (AUTO)</a-option>
                          <a-option value="NONE">无/分片 (NONE)</a-option>
                          <a-option value="COORD">指定坐标</a-option>
                        </a-select>
                        <a-input
                          v-if="selectedCell?.leftParent?.mode === 'COORD'"
                          :model-value="selectedCell.leftParent.ref || ''"
                          size="small"
                          placeholder="如 A3"
                          style="width: 85px"
                          @update:model-value="(v: string) => setParentRefCoord('leftParent', v)"
                        />
                      </div>
                    </div>

                    <div class="cr-prop-item">
                      <div class="cr-prop-label">上父格 (topParent)</div>
                      <div class="cr-parent-row">
                        <a-select
                          :model-value="selectedCell?.topParent?.mode || 'AUTO'"
                          size="small"
                          style="width: 125px"
                          @change="(v: any) => setParentMode('topParent', v)"
                        >
                          <a-option value="AUTO">自动 (AUTO)</a-option>
                          <a-option value="NONE">无/独立 (NONE)</a-option>
                          <a-option value="COORD">指定坐标</a-option>
                        </a-select>
                        <a-input
                          v-if="selectedCell?.topParent?.mode === 'COORD'"
                          :model-value="selectedCell.topParent.ref || ''"
                          size="small"
                          placeholder="如 B2"
                          style="width: 85px"
                          @update:model-value="(v: string) => setParentRefCoord('topParent', v)"
                        />
                      </div>
                    </div>

                    <div class="cr-prop-item">
                      <div class="cr-prop-label">快捷插入公式</div>
                      <a-space size="mini" wrap>
                        <a-button size="mini" @click="applyFormulaSnippet('=SUM(C3)')">分组/列求和</a-button>
                        <a-button size="mini" @click="applyFormulaSnippet('=SUM(B3:D3)')">区间求和</a-button>
                        <a-button size="mini" @click="applyFormulaSnippet('=SAFE_DIV(C3 - C3[A3:-1], C3[A3:-1])')">层次环比</a-button>
                        <a-button size="mini" @click="applyFormulaSnippet('=SUM(Sheet2!C3)')">跨表汇总</a-button>
                      </a-space>
                    </div>

                    <div class="cr-prop-item">
                      <div class="cr-prop-row">
                        <span class="cr-prop-label">跨数据集关联 (datasetJoin)</span>
                        <a-button size="mini" type="text" @click="addDatasetJoin">+ 添加</a-button>
                      </div>
                      <div v-for="(dj, idx) in selectedCell?.datasetJoin || []" :key="idx" class="cr-join-row">
                        <a-input v-model="dj.parentField" size="mini" placeholder="父格字段" @change="onSpecMutated" />
                        <span>=</span>
                        <a-input v-model="dj.targetField" size="mini" placeholder="目标字段" @change="onSpecMutated" />
                        <a-button size="mini" type="text" status="danger" @click="removeDatasetJoin(idx)">×</a-button>
                      </div>
                    </div>
                  </div>
                </a-collapse-item>

                <a-collapse-item key="alert-drill" header="条件预警与超链下钻">
                  <div class="cr-prop-form">
                    <div class="cr-prop-item cr-prop-row">
                      <span class="cr-prop-label">条件预警着色</span>
                      <a-switch :model-value="!!selectedCell?.alert?.enabled" size="small" @change="toggleAlert" />
                    </div>
                    <template v-if="selectedCell?.alert?.enabled">
                      <div class="cr-prop-item">
                        <div class="cr-prop-label">低于阈值标红（如 0.8）</div>
                        <a-input-number
                          :model-value="selectedCell.alert.lowThreshold"
                          size="small"
                          :step="0.1"
                          @change="(v: any) => setAlertThreshold('lowThreshold', v)"
                        />
                      </div>
                      <div class="cr-prop-item">
                        <div class="cr-prop-label">达标阈值标绿（如 1.0）</div>
                        <a-input-number
                          :model-value="selectedCell.alert.highThreshold"
                          size="small"
                          :step="0.1"
                          @change="(v: any) => setAlertThreshold('highThreshold', v)"
                        />
                      </div>
                    </template>

                    <a-divider style="margin: 4px 0" />

                    <div class="cr-prop-item cr-prop-row">
                      <span class="cr-prop-label">超链下钻 (DRILL_LINK)</span>
                      <a-switch :model-value="!!selectedCell?.drill?.enabled" size="small" @change="toggleDrill" />
                    </div>
                    <template v-if="selectedCell?.drill?.enabled">
                      <div class="cr-prop-item">
                        <div class="cr-prop-label">穿透目标类型</div>
                        <a-select
                          :model-value="selectedCell.drill.targetType || 'ADHOC'"
                          size="mini"
                          @change="(v: any) => setDrillField('targetType', v)"
                        >
                          <a-option value="ADHOC">自助分析明细 (ADHOC)</a-option>
                          <a-option value="REPORT">已发布报表 (REPORT)</a-option>
                          <a-option value="URL">外部链接 (URL)</a-option>
                        </a-select>
                      </div>
                      <div class="cr-prop-item">
                        <div class="cr-prop-label">目标编码 / URL</div>
                        <a-input
                          :model-value="selectedCell.drill.targetCode || ''"
                          size="mini"
                          placeholder="如 sm_trade_order 或 rptg0002"
                          @update:model-value="(v: string) => setDrillField('targetCode', v)"
                        />
                      </div>
                      <div class="cr-prop-item">
                        <div class="cr-prop-label">透传参数名</div>
                        <a-input
                          :model-value="selectedCell.drill.paramName || ''"
                          size="mini"
                          placeholder="如 region_name"
                          @update:model-value="(v: string) => setDrillField('paramName', v)"
                        />
                      </div>
                    </template>
                  </div>
                </a-collapse-item>

                <a-collapse-item key="widget" header="迷你图控件">
                  <div class="cr-prop-form">
                    <div class="cr-prop-item cr-prop-row">
                      <span class="cr-prop-label">迷你数据条 (SPARKLINE)</span>
                      <a-switch
                        :model-value="selectedCell?.widget?.type === 'SPARKLINE'"
                        size="small"
                        @change="toggleSparkline"
                      />
                    </div>
                    <div v-if="selectedCell?.widget?.type === 'SPARKLINE'" class="cr-prop-item">
                      <div class="cr-prop-label">满格基准值 (maxValue)</div>
                      <a-input-number
                        :model-value="Number(selectedCell.widget.maxValue || 1.2)"
                        size="mini"
                        :step="0.1"
                        :min="0.01"
                        @change="setSparklineMax"
                      />
                    </div>
                  </div>
                </a-collapse-item>
              </a-collapse>
            </a-tab-pane>

            <a-tab-pane key="report" title="报表">
              <div class="cr-prop-form">
                <div class="cr-prop-item">
                  <div class="cr-prop-label">报表名称</div>
                  <a-input v-model="activeDetailName" size="small" />
                </div>
                <div class="cr-prop-item">
                  <div class="cr-prop-label">填报机构</div>
                  <a-input v-model="activeSpec.meta.orgName" size="small" @change="onSpecMutated" />
                </div>
                <div class="cr-prop-item">
                  <div class="cr-prop-label">统计周期</div>
                  <a-input v-model="activeSpec.meta.periodLabel" size="small" placeholder="如 2026年12月" @change="onSpecMutated" />
                </div>

                <a-divider style="margin: 8px 0" />
                <div class="cr-prop-item">
                  <div class="cr-prop-label">PDF 纸张方向 (printConfig)</div>
                  <a-radio-group
                    :model-value="activeSpec.printConfig?.orientation || 'LANDSCAPE'"
                    type="button"
                    size="mini"
                    @change="(v: any) => setPrintConfig('orientation', v)"
                  >
                    <a-radio value="LANDSCAPE">横向 A4</a-radio>
                    <a-radio value="PORTRAIT">纵向 A4</a-radio>
                  </a-radio-group>
                </div>
                <div class="cr-prop-item">
                  <div class="cr-prop-label">动态水印表达式</div>
                  <a-input
                    :model-value="activeSpec.printConfig?.watermarkExpr || ''"
                    size="mini"
                    placeholder="如 mini-dmp · ${viewer} · ${date}"
                    @update:model-value="(v: string) => setPrintConfig('watermarkExpr', v)"
                  />
                </div>
              </div>
            </a-tab-pane>

            <a-tab-pane key="params" title="参数">
              <div class="cr-prop-form">
                <div v-for="(p, idx) in activeSpec.params" :key="idx" class="cr-param-card">
                  <div class="cr-param-card-head">
                    <strong>:{{ p.name }}</strong>
                    <a-button size="mini" type="text" status="danger" @click="removeParam(idx)">
                      删除
                    </a-button>
                  </div>
                  <a-input v-model="p.label" size="mini" placeholder="参数显示名" style="margin-bottom: 6px" @change="onSpecMutated" />
                  <a-select v-model="p.widget" size="mini" style="width: 100%; margin-bottom: 6px" @change="onSpecMutated">
                    <a-option value="INPUT">文本输入框</a-option>
                    <a-option value="SELECT">下拉单选</a-option>
                    <a-option value="MULTI_SELECT">下拉多选</a-option>
                    <a-option value="DATE_PICKER">日期选择</a-option>
                    <a-option value="MONTH_PICKER">月份选择</a-option>
                  </a-select>
                  <a-input
                    v-if="p.widget === 'SELECT' || p.widget === 'MULTI_SELECT'"
                    :model-value="(p.staticOptions || []).join(',')"
                    size="mini"
                    placeholder="候选项（逗号分隔，如 华东,华北）"
                    @update:model-value="(v: string) => { p.staticOptions = v.split(',').map((s) => s.trim()).filter(Boolean); onSpecMutated(); }"
                  />
                </div>
                <a-button size="small" type="dashed" long @click="addParam">
                  <template #icon><icon-plus /></template>
                  新增查询参数
                </a-button>
              </div>
            </a-tab-pane>
          </a-tabs>
        </div>
      </div>
      </template>
    </template>

    <!-- 发布与版本管理弹窗 -->
    <PublishShareModal
      v-model:visible="publishModalVisible"
      :report-id="activeReportId"
      :short-code="activeDetail?.shortCode"
      :published-version="activeDetail?.publishedVersion"
      @published="onPublished"
      @rolled-back="onRolledBack"
    />

    <!-- M2 多数据集配置弹窗 -->
    <DatasetConfigModal
      v-if="activeSpec"
      v-model:visible="datasetModalVisible"
      :datasets="activeSpec.datasets"
      @mutated="onSpecMutated"
      @insert-binding="applyFormulaSnippet"
    />

    <!-- M3 审计日志与 SPI 插件生态抽屉 -->
    <AuditPluginsDrawer
      v-model:visible="auditDrawerVisible"
      :report-id="activeReportId"
      :report-name="activeDetailName"
    />

    <!-- M5 异步大表导出任务中心抽屉 -->
    <ExportTasksDrawer
      v-model:visible="exportDrawerVisible"
      :report-id="publishedShortCode ? undefined : activeReportId"
      :short-code="publishedShortCode || undefined"
      :spec-override="publishedShortCode ? undefined : activeSpec"
      :params="queryParams"
      :role-headers="buildRoleHeaders()"
    />

    <!-- M5 定时推送订阅与推送记录抽屉 -->
    <SubscriptionDrawer
      v-model:visible="subscriptionDrawerVisible"
      :report-id="activeReportId"
      :report-name="activeDetailName"
      :current-params="queryParams"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import { cellRefLabel } from '../utils/chineseReportEngine';
import { useReportHistory } from '../composables/useReportHistory';
import ReportParamBar from '../components/report/ReportParamBar.vue';
import PublishShareModal from '../components/report/PublishShareModal.vue';
import NativeGridAdapter from '../components/report/NativeGridAdapter.vue';
import DatasetFieldPalette from '../components/report/DatasetFieldPalette.vue';
import DatasetConfigModal from '../components/report/DatasetConfigModal.vue';
import AuditPluginsDrawer from '../components/report/AuditPluginsDrawer.vue';
import ExportTasksDrawer from '../components/report/ExportTasksDrawer.vue';
import SubscriptionDrawer from '../components/report/SubscriptionDrawer.vue';
import type {
  CellSpec,
  DroppedFieldPayload,
  EvaluatedCell,
  EvaluatedGridPage,
  ReportDetail,
  ReportSpec,
  ReportSummary,
  SheetSpec,
  SheetTabMeta,
} from '../types/reportSpec';

const LEGACY_STORAGE_KEY = 'mini-dmp-chinese-reports-v1';

const history = useReportHistory();
const pageMode = ref<'list' | 'detail'>('list');
const listLoading = ref(false);
const listKeyword = ref('');
const listStatusFilter = ref<'ALL' | 'PUBLISHED' | 'DRAFT'>('ALL');
const listViewMode = ref<'card' | 'table'>('card');
const reportList = ref<ReportSummary[]>([]);
const activeReportId = ref('');
const activeDetail = ref<ReportDetail | null>(null);
const activeSpec = ref<ReportSpec | null>(null);
const activeDetailName = ref('');
const activeSheetIndex = ref(0);
const renamingSheetIdx = ref(-1);
const renamingSheetName = ref('');

const viewMode = ref<'preview' | 'design'>('preview');

const publishedReportCount = computed(() => reportList.value.filter((r) => r.status === 'PUBLISHED').length);
const draftReportCount = computed(() => reportList.value.filter((r) => r.status !== 'PUBLISHED').length);
const filteredReportList = computed(() => {
  const kw = listKeyword.value.trim().toLowerCase();
  return reportList.value.filter((r) => {
    if (listStatusFilter.value === 'PUBLISHED' && r.status !== 'PUBLISHED') return false;
    if (listStatusFilter.value === 'DRAFT' && r.status === 'PUBLISHED') return false;
    if (!kw) return true;
    return (
      (r.name || '').toLowerCase().includes(kw) ||
      (r.orgName || '').toLowerCase().includes(kw) ||
      (r.description || '').toLowerCase().includes(kw)
    );
  });
});

function formatReportTime(val?: string): string {
  if (!val) return '-';
  return String(val).slice(0, 16).replace('T', ' ');
}

async function openReportFromList(rpt: ReportSummary, mode: 'preview' | 'design') {
  viewMode.value = mode;
  pageMode.value = 'detail';
  await onSelectReport(rpt.reportId);
}

function backToReportList() {
  pageMode.value = 'list';
  loadReportListAndSelect();
}

async function openPublishFromList(rpt: ReportSummary) {
  activeReportId.value = rpt.reportId;
  activeDetailName.value = rpt.name;
  activeDetail.value = { ...(rpt as any), spec: activeSpec.value } as ReportDetail;
  publishModalVisible.value = true;
}

function openSubscribeFromList(rpt: ReportSummary) {
  activeReportId.value = rpt.reportId;
  activeDetailName.value = rpt.name;
  subscriptionDrawerVisible.value = true;
}

async function deleteReportFromList(rpt: ReportSummary) {
  try {
    await dmpApi.deleteReport(rpt.reportId);
    Message.success(`已删除报表「${rpt.name}」`);
    if (activeReportId.value === rpt.reportId) activeReportId.value = '';
    await loadReportListAndSelect();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}
const inspectorTab = ref('cell');
const rendering = ref(false);
const saving = ref(false);
const exporting = ref(false);
const exportingPdf = ref(false);
const migrating = ref(false);
const publishModalVisible = ref(false);
const datasetModalVisible = ref(false);
const auditDrawerVisible = ref(false);
const exportDrawerVisible = ref(false);
const subscriptionDrawerVisible = ref(false);

const queryParams = ref<Record<string, any>>({});
const viewerRole = ref<string>('admin');
const renderPage = ref<EvaluatedGridPage | null>(null);

const publishedShortCode = ref<string>('');
const pubMeta = ref<any>(null);

const selStart = ref({ r: 0, c: 0 });
const selEnd = ref({ r: 0, c: 0 });
const formulaInput = ref('');
const formulaInputRef = ref<any>(null);

const bgSwatches = ['', '#f0f5ff', '#e8f3ff', '#f2e8ff', '#f7f8fa', '#fff7e6', '#f6ffed'];

const viewerRoleLabel = computed(() => {
  if (viewerRole.value === 'regional_manager') return '大区经理（华东 RLS）';
  if (viewerRole.value === 'analyst') return '分析师（标准权限）';
  return '管理员（全量权限）';
});

const resolvedWatermark = computed(() => {
  const expr = publishedShortCode.value
    ? pubMeta.value?.printConfig?.watermarkExpr
    : activeSpec.value?.printConfig?.watermarkExpr;
  if (!expr) return '';
  const viewer = viewerRole.value === 'admin' ? 'data_team' : `user_${viewerRole.value}`;
  const today = new Date().toISOString().slice(0, 10);
  return String(expr)
    .replace(/\$\{viewer\}/g, viewer)
    .replace(/\$\{role\}/g, viewerRole.value)
    .replace(/\$\{date\}/g, today);
});

const legacyTemplatesCount = computed(() => {
  try {
    const raw = localStorage.getItem(LEGACY_STORAGE_KEY);
    if (!raw) return 0;
    const arr = JSON.parse(raw);
    return Array.isArray(arr) ? arr.filter((t: any) => !t.builtin).length : 0;
  } catch {
    return 0;
  }
});

const activeSheet = computed<SheetSpec | null>(() => {
  if (!activeSpec.value || !activeSpec.value.sheets?.length) return null;
  const idx = Math.max(0, Math.min(activeSheetIndex.value, activeSpec.value.sheets.length - 1));
  return activeSpec.value.sheets[idx];
});

const previewSheetTabs = computed<SheetTabMeta[]>(() => {
  if (renderPage.value?.sheets && renderPage.value.sheets.length > 0) {
    return renderPage.value.sheets;
  }
  if (publishedShortCode.value && Array.isArray(pubMeta.value?.sheets)) {
    return pubMeta.value.sheets;
  }
  if (activeSpec.value?.sheets?.length) {
    return activeSpec.value.sheets.map((s, idx) => ({
      index: idx,
      sheetId: s.sheetId || `sheet_${idx + 1}`,
      name: s.name || `Sheet${idx + 1}`,
    }));
  }
  return [];
});

const selectedCell = computed<CellSpec | null>(() => {
  if (!activeSheet.value) return null;
  return getDesignCell(selStart.value.r, selStart.value.c);
});

// ==================== M4 多 Sheet 管理与字段拖拽放置 ====================
function switchDesignSheet(idx: number) {
  if (!activeSpec.value?.sheets?.length) return;
  activeSheetIndex.value = Math.max(0, Math.min(idx, activeSpec.value.sheets.length - 1));
  selStart.value = { r: 0, c: 0 };
  selEnd.value = { r: 0, c: 0 };
  syncFormulaBar();
}

function switchPreviewSheet(idx: number) {
  activeSheetIndex.value = idx;
  runServerRender(1);
}

function addSheet() {
  if (!activeSpec.value) return;
  const nextNo = activeSpec.value.sheets.length + 1;
  const newSheet: SheetSpec = {
    sheetId: `sheet_${Date.now()}`,
    name: `Sheet${nextNo}`,
    rows: 8,
    cols: 6,
    freezeRows: 1,
    cells: {
      '0,0': { value: `工作表 ${nextNo}`, style: { bold: true, align: 'center', bg: '#e8f3ff' } },
    },
  };
  activeSpec.value.sheets.push(newSheet);
  activeSheetIndex.value = activeSpec.value.sheets.length - 1;
  selStart.value = { r: 0, c: 0 };
  selEnd.value = { r: 0, c: 0 };
  syncFormulaBar();
  onSpecMutated();
  Message.success(`已新增工作表 ${newSheet.name}`);
}

function startRenameSheet(idx: number) {
  const sh = activeSpec.value?.sheets?.[idx];
  if (!sh) return;
  renamingSheetIdx.value = idx;
  renamingSheetName.value = sh.name || `Sheet${idx + 1}`;
}

function commitRenameSheet(idx: number) {
  if (renamingSheetIdx.value !== idx) return;
  const sh = activeSpec.value?.sheets?.[idx];
  const nextName = renamingSheetName.value.trim();
  if (sh && nextName && sh.name !== nextName) {
    sh.name = nextName;
    onSpecMutated();
  }
  renamingSheetIdx.value = -1;
}

function deleteSheet(idx: number) {
  if (!activeSpec.value || activeSpec.value.sheets.length <= 1) return;
  const removed = activeSpec.value.sheets.splice(idx, 1)[0];
  if (activeSheetIndex.value >= activeSpec.value.sheets.length) {
    activeSheetIndex.value = activeSpec.value.sheets.length - 1;
  }
  selStart.value = { r: 0, c: 0 };
  selEnd.value = { r: 0, c: 0 };
  syncFormulaBar();
  onSpecMutated();
  Message.info(`已删除工作表 ${removed?.name || ''}`);
}

function applyFieldToCell(r: number, c: number, field: DroppedFieldPayload) {
  if (!activeSheet.value) return;
  const cell = getDesignCell(r, c);
  cell.value = `\${${field.dsId}.${field.field}}`;
  const style = ensureStyle(cell);
  if (field.kind === 'dimension') {
    cell.expand = 'DOWN';
    cell.mergeSame = true;
    style.align = 'center';
  } else if (field.kind === 'metric') {
    cell.expand = 'NONE';
    cell.agg = 'SUM';
    style.align = 'right';
    const lower = field.field.toLowerCase();
    if (/(rate|ratio|pct|percent)/.test(lower)) {
      style.format = 'percent';
    } else if (/(gmv|amt|amount|revenue|sales|profit|cost|price|budget)/.test(lower)) {
      style.format = 'currency';
    } else {
      style.format = 'number';
    }
  }
  // 自动填充上方表头（若上方单元格为空）
  if (r > 0) {
    const headerCell = getDesignCell(r - 1, c);
    if (!headerCell.value && !headerCell.hidden) {
      headerCell.value = field.label || field.field;
      const hs = ensureStyle(headerCell);
      hs.bold = true;
      hs.align = 'center';
      if (!hs.bg) hs.bg = '#e8f3ff';
    }
  }
  selStart.value = { r, c };
  selEnd.value = { r, c };
  syncFormulaBar();
  onSpecMutated();
  Message.success(`已绑定字段 ${field.label || field.field} 到 ${cellRefLabel(r, c)}`);
}

function handleDropField(payload: { r: number; c: number; field: DroppedFieldPayload }) {
  applyFieldToCell(payload.r, payload.c, payload.field);
}

function handleQuickInsertField(field: DroppedFieldPayload) {
  applyFieldToCell(selStart.value.r, selStart.value.c, field);
}

const hasUnsavedChanges = ref(false);

function onSpecMutated() {
  hasUnsavedChanges.value = true;
  history.recordChange(activeSpec.value);
}

function clearSelectedCells() {
  const cells = getSelectedCells();
  if (!cells.length) return;
  let changed = false;
  for (const cell of cells) {
    if (cell.value) {
      cell.value = '';
      changed = true;
    }
  }
  if (changed) {
    formulaInput.value = '';
    onSpecMutated();
  }
}

function handleUndo() {
  const prev = history.undo(activeSpec.value);
  if (prev) {
    activeSpec.value = prev;
    hasUnsavedChanges.value = true;
    syncFormulaBar();
  }
}

function handleRedo() {
  const next = history.redo(activeSpec.value);
  if (next) {
    activeSpec.value = next;
    hasUnsavedChanges.value = true;
    syncFormulaBar();
  }
}

function onKeyDown(e: KeyboardEvent) {
  if (viewMode.value !== 'design') return;
  const key = e.key.toLowerCase();
  if ((e.metaKey || e.ctrlKey) && key === 's') {
    e.preventDefault();
    saveCurrentDraft();
    return;
  }
  const tag = (e.target as HTMLElement)?.tagName;
  if (tag === 'INPUT' || tag === 'TEXTAREA') return;
  if ((e.metaKey || e.ctrlKey) && key === 'z') {
    e.preventDefault();
    if (e.shiftKey) handleRedo();
    else handleUndo();
  } else if ((e.metaKey || e.ctrlKey) && key === 'y') {
    e.preventDefault();
    handleRedo();
  } else if ((e.metaKey || e.ctrlKey) && key === 'b') {
    e.preventDefault();
    toggleBold();
  } else if (e.key === 'Delete' || e.key === 'Backspace') {
    e.preventDefault();
    clearSelectedCells();
  }
}

function buildRoleHeaders(): Record<string, string> {
  const headers: Record<string, string> = {
    'X-User-Id': viewerRole.value === 'admin' ? 'data_team' : `user_${viewerRole.value}`,
    'X-User-Role': viewerRole.value,
  };
  if (viewerRole.value === 'regional_manager') {
    headers['X-User-Region'] = encodeURIComponent('华东');
  }
  return headers;
}

function parsePublishedCodeFromHash(): string {
  const hash = window.location.hash || '';
  const qIdx = hash.indexOf('?');
  if (qIdx < 0) return '';
  const sp = new URLSearchParams(hash.slice(qIdx + 1));
  return sp.get('r') || '';
}

async function initByRoute() {
  const pubCode = parsePublishedCodeFromHash();
  publishedShortCode.value = pubCode;
  if (pubCode) {
    await loadPublishedReport(pubCode);
  } else {
    await loadReportListAndSelect();
  }
}

async function loadPublishedReport(shortCode: string) {
  rendering.value = true;
  try {
    pubMeta.value = await dmpApi.getPublishedReportMeta(shortCode);
    activeSheetIndex.value = 0;
    queryParams.value = {};
    await runServerRender(1);
  } catch (e: any) {
    Message.error(e.message || '加载发布报表失败');
  } finally {
    rendering.value = false;
  }
}

async function loadReportListAndSelect(preferId?: string) {
  listLoading.value = true;
  try {
    const res = await dmpApi.listReports();
    reportList.value = res.items || [];
    if (preferId || pageMode.value === 'detail') {
      const targetId = preferId || activeReportId.value || reportList.value[0]?.reportId;
      if (targetId) {
        await onSelectReport(targetId);
      }
    }
  } catch (e: any) {
    Message.error(e.message || '加载报表列表失败');
  } finally {
    listLoading.value = false;
  }
}

async function onSelectReport(reportId: any) {
  const id = String(reportId || '');
  if (!id) return;
  activeReportId.value = id;
  try {
    const detail: ReportDetail = await dmpApi.getReport(id);
    activeDetail.value = detail;
    activeDetailName.value = detail.name;
    activeSpec.value = detail.spec;
    activeSheetIndex.value = 0;
    history.reset(detail.spec);
    queryParams.value = {};
    selStart.value = { r: 0, c: 0 };
    selEnd.value = { r: 0, c: 0 };
    syncFormulaBar();
    await runServerRender(1);
  } catch (e: any) {
    Message.error(e.message || '加载报表详情失败');
  }
}

async function runServerRender(pageNo = 1) {
  rendering.value = true;
  try {
    if (publishedShortCode.value) {
      renderPage.value = await dmpApi.renderPublishedReport(
        publishedShortCode.value,
        { params: queryParams.value, sheetIndex: activeSheetIndex.value, pageNo, pageSize: 100 },
        buildRoleHeaders()
      );
    } else if (activeReportId.value && activeSpec.value) {
      renderPage.value = await dmpApi.renderReportDraft(
        activeReportId.value,
        { specOverride: activeSpec.value, params: queryParams.value, sheetIndex: activeSheetIndex.value, pageNo, pageSize: 100 },
        buildRoleHeaders()
      );
    }
  } catch (e: any) {
    Message.error(e.message || '服务端渲染报表失败');
  } finally {
    rendering.value = false;
  }
}

function onViewModeChange(mode: any) {
  if (mode === 'preview') {
    runServerRender(1);
  } else {
    syncFormulaBar();
  }
}

async function saveCurrentDraft() {
  if (!activeSpec.value) return;
  saving.value = true;
  try {
    const name = activeDetailName.value.trim() || activeSpec.value.meta.title || '未命名报表';
    activeSpec.value.meta.title = name;
    const saved = await dmpApi.saveReportDraft({
      reportId: activeReportId.value,
      name,
      orgName: activeSpec.value.meta.orgName || 'mini-dmp 经营分析中心',
      description: activeSpec.value.meta.description || '',
      spec: activeSpec.value,
    });
    activeDetail.value = saved;
    activeReportId.value = saved.reportId;
    hasUnsavedChanges.value = false;
    Message.success(`草稿已持久化至服务端（v${saved.draftVersion}）`);
    const listRes = await dmpApi.listReports();
    reportList.value = listRes.items || [];
  } catch (e: any) {
    Message.error(e.message || '保存草稿失败');
  } finally {
    saving.value = false;
  }
}

async function createNewTemplate() {
  const id = `rpt_${Date.now()}`;
  const blankSpec: ReportSpec = {
    specVersion: '1.0',
    meta: { title: '新建经营分析报表', orgName: 'mini-dmp 经营分析中心', periodLabel: '2026年12月' },
    params: [],
    datasets: [
      {
        id: 'ds1',
        name: '交易语义模型',
        provider: 'SEMANTIC',
        modelCode: 'sm_trade_order',
        dimensions: ['region_name', 'channel'],
        metrics: ['gmv', 'order_cnt'],
        filters: [],
      },
    ],
    sheets: [
      {
        sheetId: 'sheet_1',
        name: 'Sheet1',
        rows: 5,
        cols: 5,
        freezeRows: 2,
        cells: {
          '0,0': { value: '新建经营分析报表', rowSpan: 1, colSpan: 5, style: { bold: true, align: 'center', fontSize: 16, bg: '#f0f5ff' } },
          '0,1': { value: '', hidden: true },
          '0,2': { value: '', hidden: true },
          '0,3': { value: '', hidden: true },
          '0,4': { value: '', hidden: true },
          '1,0': { value: '销售大区', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
          '1,1': { value: '下单渠道', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
          '1,2': { value: 'GMV (元)', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
          '1,3': { value: '订单数', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
          '1,4': { value: '客单价', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
          '2,0': { value: '${ds1.region_name}', expand: 'DOWN', mergeSame: true, style: { bold: true, align: 'center' } },
          '2,1': { value: '${ds1.channel}', expand: 'DOWN', style: { align: 'center' } },
          '2,2': { value: '${ds1.gmv}', agg: 'SUM', style: { align: 'right', format: 'currency' } },
          '2,3': { value: '${ds1.order_cnt}', agg: 'SUM', style: { align: 'right', format: 'number' } },
          '2,4': { value: '=SAFE_DIV(C3, D3)', style: { align: 'right', format: 'currency' } },
          '3,0': { value: '总计', rowSpan: 1, colSpan: 2, style: { bold: true, align: 'center', bg: '#e8f3ff' } },
          '3,1': { value: '', hidden: true },
          '3,2': { value: '=SUM(C3)', style: { bold: true, align: 'right', format: 'currency', bg: '#e8f3ff' } },
          '3,3': { value: '=SUM(D3)', style: { bold: true, align: 'right', format: 'number', bg: '#f0f5ff' } },
          '3,4': { value: '=SAFE_DIV(C4, D4)', style: { bold: true, align: 'right', format: 'currency', bg: '#f0f5ff' } },
        },
      },
    ],
  };
  try {
    const saved = await dmpApi.saveReportDraft({
      reportId: id,
      name: blankSpec.meta.title,
      orgName: blankSpec.meta.orgName,
      spec: blankSpec,
    });
    pageMode.value = 'detail';
    viewMode.value = 'design';
    await loadReportListAndSelect(saved.reportId);
    Message.success('已创建新报表并保存至服务端');
  } catch (e: any) {
    Message.error(e.message || '创建报表失败');
  }
}

async function deleteCurrentReport() {
  if (!activeReportId.value) return;
  try {
    await dmpApi.deleteReport(activeReportId.value);
    Message.success('报表已删除');
    activeReportId.value = '';
    pageMode.value = 'list';
    await loadReportListAndSelect();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

async function handleExportXlsx() {
  exporting.value = true;
  try {
    await dmpApi.exportReportFile(
      {
        format: 'XLSX',
        reportId: publishedShortCode.value ? undefined : activeReportId.value,
        shortCode: publishedShortCode.value || undefined,
        fileName: publishedShortCode.value ? (pubMeta.value?.name || 'report') : (activeDetailName.value || 'report'),
        specOverride: publishedShortCode.value ? undefined : activeSpec.value,
        params: queryParams.value,
      },
      buildRoleHeaders()
    );
    Message.success('已导出原生 Excel (.xlsx) 文件');
  } catch (e: any) {
    Message.error(e.message || '导出失败');
  } finally {
    exporting.value = false;
  }
}

async function handleExportPdf() {
  exportingPdf.value = true;
  try {
    await dmpApi.exportReportFile(
      {
        format: 'PDF',
        reportId: publishedShortCode.value ? undefined : activeReportId.value,
        shortCode: publishedShortCode.value || undefined,
        fileName: publishedShortCode.value ? (pubMeta.value?.name || 'report') : (activeDetailName.value || 'report'),
        specOverride: publishedShortCode.value ? undefined : activeSpec.value,
        params: queryParams.value,
      },
      buildRoleHeaders()
    );
    Message.success('已导出分页中文 PDF 文件（含页眉重复与动态水印）');
  } catch (e: any) {
    Message.error(e.message || '导出 PDF 失败');
  } finally {
    exportingPdf.value = false;
  }
}

function handleDrillClick(widgetData: Record<string, any>) {
  const url = String(widgetData?.url || '');
  if (!url) return;
  if (url.startsWith('#/')) {
    window.location.hash = url;
    Message.info(`已下钻至 ${widgetData.targetType === 'ADHOC' ? '自助分析' : '目标电子表格'}：${widgetData.paramValue || ''}`);
  } else {
    window.open(url, '_blank', 'noopener,noreferrer');
  }
}

function handlePrint() {
  window.print();
}

function exitPublishedMode() {
  window.location.hash = '#/reports';
}

function onPublished(detail: ReportDetail) {
  activeDetail.value = detail;
  loadReportListAndSelect(detail.reportId);
}

function onRolledBack(detail: ReportDetail) {
  activeDetail.value = detail;
  activeSpec.value = detail.spec;
  history.reset(detail.spec);
  runServerRender(1);
}

async function migrateLegacyTemplates() {
  migrating.value = true;
  try {
    const raw = localStorage.getItem(LEGACY_STORAGE_KEY);
    if (!raw) return;
    const arr = JSON.parse(raw);
    let count = 0;
    for (const old of arr) {
      if (old.builtin) continue;
      const convertedCells: Record<string, CellSpec> = {};
      for (const [k, v] of Object.entries<any>(old.cells || {})) {
        convertedCells[k] = { ...v, expand: String(v.expand || 'NONE').toUpperCase() };
      }
      const spec: ReportSpec = {
        specVersion: '1.0',
        meta: { title: old.name, orgName: old.orgName || 'mini-dmp', periodLabel: old.periodLabel || '' },
        params: [],
        datasets: (old.datasets || []).map((d: any) => ({
          id: d.id || 'ds1',
          name: d.name || 'SQL数据集',
          provider: 'SQL',
          dsCode: d.dsCode || 'ds_local_duckdb',
          sql: d.sql || '',
        })),
        sheets: [{ sheetId: 'sheet_1', name: 'Sheet1', rows: old.rows || 6, cols: old.cols || 6, cells: convertedCells }],
      };
      await dmpApi.saveReportDraft({ reportId: old.id, name: old.name, orgName: old.orgName, spec });
      count++;
    }
    localStorage.removeItem(LEGACY_STORAGE_KEY);
    Message.success(`已成功迁移 ${count} 张旧版模板至服务端`);
    await loadReportListAndSelect();
  } catch (e: any) {
    Message.error(e.message || '迁移失败');
  } finally {
    migrating.value = false;
  }
}

// ==================== 设计器操作 ====================
function getDesignCell(r: number, c: number): CellSpec {
  const sheet = activeSheet.value;
  if (!sheet) return { value: '' };
  const key = `${r},${c}`;
  if (!sheet.cells[key]) {
    sheet.cells[key] = { value: '', rowSpan: 1, colSpan: 1, expand: 'NONE', style: { align: 'left' } };
  }
  return sheet.cells[key];
}

function syncFormulaBar() {
  formulaInput.value = selectedCell.value?.value || '';
}

function focusFormulaInput() {
  formulaInputRef.value?.focus?.();
}

function commitFormulaInput() {
  if (!selectedCell.value) return;
  selectedCell.value.value = formulaInput.value;
  onSpecMutated();
}

function applyFormulaSnippet(expr: string) {
  if (!selectedCell.value) return;
  selectedCell.value.value = expr;
  formulaInput.value = expr;
  onSpecMutated();
  Message.success(`已写入单元格 ${cellRefLabel(selStart.value.r, selStart.value.c)}`);
}

function mergeSelection() {
  const r1 = Math.min(selStart.value.r, selEnd.value.r);
  const r2 = Math.max(selStart.value.r, selEnd.value.r);
  const c1 = Math.min(selStart.value.c, selEnd.value.c);
  const c2 = Math.max(selStart.value.c, selEnd.value.c);
  if (r1 === r2 && c1 === c2) return;
  const topLeft = getDesignCell(r1, c1);
  topLeft.rowSpan = r2 - r1 + 1;
  topLeft.colSpan = c2 - c1 + 1;
  topLeft.hidden = false;
  for (let r = r1; r <= r2; r++) {
    for (let c = c1; c <= c2; c++) {
      if (r !== r1 || c !== c1) {
        const cell = getDesignCell(r, c);
        cell.hidden = true;
        cell.rowSpan = 1;
        cell.colSpan = 1;
      }
    }
  }
  onSpecMutated();
}

function splitSelection() {
  const cell = selectedCell.value;
  if (!cell) return;
  const rs = cell.rowSpan || 1;
  const cs = cell.colSpan || 1;
  for (let r = selStart.value.r; r < selStart.value.r + rs; r++) {
    for (let c = selStart.value.c; c < selStart.value.c + cs; c++) {
      const target = getDesignCell(r, c);
      target.hidden = false;
      target.rowSpan = 1;
      target.colSpan = 1;
    }
  }
  onSpecMutated();
}

function ensureStyle(cell: CellSpec) {
  if (!cell.style) cell.style = { align: 'left' };
  return cell.style;
}

function getSelectedCells(): CellSpec[] {
  if (!activeSheet.value) return [];
  const r1 = Math.min(selStart.value.r, selEnd.value.r);
  const r2 = Math.max(selStart.value.r, selEnd.value.r);
  const c1 = Math.min(selStart.value.c, selEnd.value.c);
  const c2 = Math.max(selStart.value.c, selEnd.value.c);
  const list: CellSpec[] = [];
  for (let r = r1; r <= r2; r++) {
    for (let c = c1; c <= c2; c++) {
      const cell = getDesignCell(r, c);
      if (!cell.hidden) list.push(cell);
    }
  }
  return list;
}

function toggleBold() {
  const cells = getSelectedCells();
  if (!cells.length) return;
  const nextBold = !selectedCell.value?.style?.bold;
  for (const cell of cells) {
    ensureStyle(cell).bold = nextBold;
  }
  onSpecMutated();
}

function setAlign(v: any) {
  const cells = getSelectedCells();
  if (!cells.length) return;
  for (const cell of cells) {
    ensureStyle(cell).align = v;
  }
  onSpecMutated();
}

function setFormat(v: any) {
  const cells = getSelectedCells();
  if (!cells.length) return;
  for (const cell of cells) {
    ensureStyle(cell).format = v;
  }
  onSpecMutated();
}

function setBg(bg: string) {
  const cells = getSelectedCells();
  if (!cells.length) return;
  for (const cell of cells) {
    ensureStyle(cell).bg = bg || undefined;
  }
  onSpecMutated();
}

function setExpand(v: any) {
  if (!selectedCell.value) return;
  selectedCell.value.expand = v;
  onSpecMutated();
}

function setParentMode(which: 'leftParent' | 'topParent', mode: 'AUTO' | 'NONE' | 'COORD') {
  if (!selectedCell.value) return;
  if (mode === 'AUTO') {
    delete selectedCell.value[which];
  } else {
    selectedCell.value[which] = { mode, ref: selectedCell.value[which]?.ref || '' };
  }
  onSpecMutated();
}

function setParentRefCoord(which: 'leftParent' | 'topParent', refCoord: string) {
  if (!selectedCell.value) return;
  if (!selectedCell.value[which]) selectedCell.value[which] = { mode: 'COORD', ref: '' };
  selectedCell.value[which]!.ref = refCoord.trim().toUpperCase();
  onSpecMutated();
}

function addDatasetJoin() {
  if (!selectedCell.value) return;
  if (!selectedCell.value.datasetJoin) selectedCell.value.datasetJoin = [];
  selectedCell.value.datasetJoin.push({ parentField: '', targetField: '' });
  onSpecMutated();
}

function removeDatasetJoin(idx: number) {
  if (!selectedCell.value?.datasetJoin) return;
  selectedCell.value.datasetJoin.splice(idx, 1);
  onSpecMutated();
}

function setAgg(v: any) {
  if (!selectedCell.value) return;
  selectedCell.value.agg = v;
  onSpecMutated();
}

function setMergeSame(v: any) {
  if (!selectedCell.value) return;
  selectedCell.value.mergeSame = !!v;
  onSpecMutated();
}

function setDiagonal(v: any) {
  if (!selectedCell.value) return;
  ensureStyle(selectedCell.value).diagonal = !!v;
  onSpecMutated();
}

function toggleAlert(v: any) {
  if (!selectedCell.value) return;
  if (!selectedCell.value.alert) {
    selectedCell.value.alert = { enabled: !!v, lowThreshold: 0.8, highThreshold: 1.0 };
  } else {
    selectedCell.value.alert.enabled = !!v;
  }
  onSpecMutated();
}

function setAlertThreshold(key: 'lowThreshold' | 'highThreshold', v: any) {
  if (!selectedCell.value?.alert) return;
  selectedCell.value.alert[key] = Number(v);
  onSpecMutated();
}

function toggleDrill(v: any) {
  if (!selectedCell.value) return;
  if (!selectedCell.value.drill) {
    selectedCell.value.drill = { enabled: !!v, targetType: 'ADHOC', targetCode: 'sm_trade_order', paramName: 'region_name', label: '点击下钻明细' };
  } else {
    selectedCell.value.drill.enabled = !!v;
  }
  onSpecMutated();
}

function setDrillField(key: string, v: any) {
  if (!selectedCell.value?.drill) return;
  selectedCell.value.drill[key] = v;
  onSpecMutated();
}

function toggleSparkline(v: any) {
  if (!selectedCell.value) return;
  if (v) {
    selectedCell.value.widget = { type: 'SPARKLINE', chartType: 'BAR', maxValue: 1.2 };
  } else if (selectedCell.value.widget?.type === 'SPARKLINE') {
    delete selectedCell.value.widget;
  }
  onSpecMutated();
}

function setSparklineMax(v: any) {
  if (!selectedCell.value?.widget) return;
  selectedCell.value.widget.maxValue = Number(v) || 1.0;
  onSpecMutated();
}

function setPrintConfig(key: 'orientation' | 'watermarkExpr', v: string) {
  if (!activeSpec.value) return;
  if (!activeSpec.value.printConfig) {
    activeSpec.value.printConfig = { orientation: 'LANDSCAPE', paperSize: 'A4', repeatHeaderRows: [0, 1] };
  }
  activeSpec.value.printConfig[key] = v;
  onSpecMutated();
}

function addRow() {
  if (activeSheet.value) {
    activeSheet.value.rows += 1;
    onSpecMutated();
  }
}

function addCol() {
  if (activeSheet.value) {
    activeSheet.value.cols += 1;
    onSpecMutated();
  }
}

function addParam() {
  if (!activeSpec.value) return;
  const idx = (activeSpec.value.params?.length || 0) + 1;
  activeSpec.value.params.push({
    name: `param_${idx}`,
    label: `查询参数 ${idx}`,
    widget: 'INPUT',
    staticOptions: [],
  });
  onSpecMutated();
}

function removeParam(idx: number) {
  if (!activeSpec.value) return;
  activeSpec.value.params.splice(idx, 1);
  onSpecMutated();
}

function cellInlineStyle(cell: EvaluatedCell) {
  const st = cell.style || {};
  return {
    fontWeight: st.bold ? 600 : 400,
    textAlign: st.align || 'left',
    fontSize: st.fontSize ? `${st.fontSize}px` : '13px',
    background: cell.alertClass ? undefined : st.bg || undefined,
    color: cell.alertClass ? undefined : st.color || undefined,
  };
}

function diagParts(text: string): [string, string] {
  const parts = String(text || '').split('\\');
  return [parts[0]?.trim() || '', parts[1]?.trim() || ''];
}

watch(viewerRole, () => {
  runServerRender(1);
});

onMounted(() => {
  initByRoute();
  window.addEventListener('hashchange', initByRoute);
  window.addEventListener('keydown', onKeyDown);
});

onUnmounted(() => {
  window.removeEventListener('hashchange', initByRoute);
  window.removeEventListener('keydown', onKeyDown);
});
</script>

<style scoped>
.cr-shell {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.cr-topbar,
.cr-pub-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  background: var(--color-bg-2);
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
}
.cr-topbar-left,
.cr-pub-left {
  display: flex;
  align-items: center;
  gap: 10px;
}
.cr-save-status {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--dmp-text-muted);
  padding: 0 6px;
}
.cr-save-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #10b981;
}
.cr-save-status.is-dirty {
  color: #b45309;
}
.cr-save-status.is-dirty .cr-save-dot {
  background: #f59e0b;
}
.cr-pub-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--color-text-1);
}
.cr-pub-sub {
  font-size: 12.5px;
  color: var(--color-text-3);
}
.cr-preview-card {
  background: var(--color-bg-2);
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
  padding: 18px;
}
.cr-paper {
  position: relative;
  overflow: hidden;
}
.cr-watermark {
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%) rotate(-24deg);
  font-size: 28px;
  font-weight: 700;
  color: rgba(22, 93, 255, 0.08);
  white-space: nowrap;
  pointer-events: none;
  user-select: none;
  z-index: 2;
}
.cr-drill-link {
  color: #165dff;
  text-decoration: none;
  font-weight: 600;
  cursor: pointer;
}
.cr-drill-link:hover {
  text-decoration: underline;
}
.cr-drill-arrow {
  font-size: 11px;
  opacity: 0.75;
}
.cr-spark-wrap {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 118px;
}
.cr-spark-svg {
  width: 62px;
  height: 14px;
  flex-shrink: 0;
}
.cr-spark-val {
  min-width: 44px;
  text-align: right;
}
.cr-paper-meta {
  display: flex;
  justify-content: space-between;
  font-size: 12.5px;
  color: var(--color-text-2);
  margin-bottom: 10px;
}
.cr-preview-table-wrap {
  overflow-x: auto;
}
.cr-table {
  width: 100%;
  border-collapse: collapse;
  background: #fff;
}
.cr-td {
  border: 1px solid #d9d9d9;
  padding: 7px 10px;
  white-space: nowrap;
  position: relative;
}
.cr-td.alert-low {
  background: #fff1f0 !important;
  color: #cf1322 !important;
}
.cr-td.alert-high {
  background: #f6ffed !important;
  color: #389e0d !important;
}
.cr-td.is-diagonal {
  background-image: linear-gradient(
    to top right,
    transparent calc(50% - 1px),
    #bfbfbf 50%,
    transparent calc(50% + 1px)
  ) !important;
  min-width: 110px;
  height: 54px;
}
.diag-top-right {
  position: absolute;
  top: 4px;
  right: 8px;
  font-size: 11.5px;
}
.diag-bottom-left {
  position: absolute;
  bottom: 4px;
  left: 8px;
  font-size: 11.5px;
}
.cr-paper-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 12px;
  font-size: 12px;
  color: var(--color-text-3);
}
.cr-designer {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}
.cr-designer-main {
  flex: 1;
  min-width: 0;
  background: var(--color-bg-2);
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.cr-design-toolbar {
  padding-bottom: 8px;
  border-bottom: 1px solid var(--color-border-2);
}
.cr-design-hint {
  font-size: 11.5px;
  color: var(--color-text-3);
}
.cr-swatch-group {
  display: inline-flex;
  gap: 4px;
  vertical-align: middle;
}
.cr-swatch {
  width: 18px;
  height: 18px;
  border: 1px solid #d9d9d9;
  border-radius: 3px;
  cursor: pointer;
}
.cr-formula-bar {
  display: flex;
  align-items: center;
  gap: 8px;
}
.cr-cell-badge {
  min-width: 46px;
  text-align: center;
  font-weight: 600;
  font-size: 12px;
  padding: 3px 6px;
  background: var(--color-fill-2);
  border-radius: 4px;
}
.cr-fx-icon {
  font-family: Georgia, serif;
  font-style: italic;
  font-weight: 700;
  color: #165dff;
}
.cr-inspector {
  width: 320px;
  flex-shrink: 0;
  background: var(--color-bg-2);
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
  padding: 10px 12px;
}
.cr-prop-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.cr-prop-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.cr-prop-row {
  display: flex;
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}
.cr-parent-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
.cr-join-row {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 4px;
}
.cr-prop-label {
  font-size: 12px;
  color: var(--color-text-2);
}
.cr-ds-mini-card,
.cr-param-card {
  padding: 8px;
  border: 1px solid var(--color-border-2);
  border-radius: 6px;
  background: var(--color-fill-1);
}
.cr-ds-mini-head,
.cr-param-card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 4px;
  font-size: 12px;
}
.cr-ds-mini-sub {
  font-size: 11.5px;
  color: var(--color-text-3);
}
.cr-sheet-bar {
  display: flex;
  align-items: center;
  gap: 4px;
  padding-top: 8px;
  margin-top: 6px;
  border-top: 1px solid var(--color-border-2);
  overflow-x: auto;
}
.cr-sheet-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 12px;
  font-size: 12px;
  border: 1px solid var(--color-border-2);
  border-radius: 5px 5px 0 0;
  background: var(--color-fill-1);
  color: var(--color-text-2);
  cursor: pointer;
  user-select: none;
  white-space: nowrap;
}
.cr-sheet-tab.is-active {
  background: #fff;
  color: #165dff;
  font-weight: 600;
  border-color: #165dff;
  border-bottom-color: #fff;
}
.cr-sheet-close {
  font-size: 13px;
  line-height: 1;
  color: var(--color-text-3);
  padding: 0 2px;
  border-radius: 3px;
}
.cr-sheet-close:hover {
  background: rgba(245, 63, 63, 0.12);
  color: #f53f3f;
}
.cr-sheet-rename-input {
  width: 86px;
  font-size: 12px;
  padding: 1px 4px;
  border: 1px solid #165dff;
  border-radius: 3px;
  outline: none;
}
.cr-sheet-add {
  padding: 4px 10px;
  font-size: 12px;
  border: 1px dashed var(--color-border-3);
  border-radius: 5px;
  background: transparent;
  color: var(--color-text-2);
  cursor: pointer;
  white-space: nowrap;
}
.cr-sheet-add:hover {
  border-color: #165dff;
  color: #165dff;
  background: #e8f3ff;
}
@media print {
  .no-print {
    display: none !important;
  }
  .cr-shell {
    gap: 0 !important;
  }
  .cr-preview-card {
    border: none !important;
    border-radius: 0 !important;
    padding: 0 !important;
    background: #ffffff !important;
    box-shadow: none !important;
    -webkit-print-color-adjust: exact;
    print-color-adjust: exact;
  }
  .cr-paper,
  .cr-preview-table-wrap {
    overflow: visible !important;
  }
  .cr-table {
    width: 100% !important;
    font-size: 12px;
  }
  .cr-table tr {
    page-break-inside: avoid;
    break-inside: avoid;
  }
}
.cr-list-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 14px 16px;
  background: var(--dmp-surface, var(--color-bg-2));
  border: 1px solid var(--dmp-border, var(--color-border-2));
  border-radius: 8px;
}
.cr-list-header-left {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.cr-list-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--dmp-text, var(--color-text-1));
}
.cr-list-stats {
  font-size: 12px;
  color: var(--dmp-text-secondary, var(--color-text-3));
}
.cr-list-empty {
  padding: 48px 16px;
  text-align: center;
  background: var(--dmp-surface, var(--color-bg-2));
  border: 1px solid var(--dmp-border, var(--color-border-2));
  border-radius: 8px;
}
.cr-list-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(310px, 1fr));
  gap: 12px;
}
.cr-report-card {
  padding: 14px 16px;
  background: var(--dmp-surface, var(--color-bg-2));
  border: 1px solid var(--dmp-border, var(--color-border-2));
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  cursor: pointer;
  transition: border-color 0.15s ease, box-shadow 0.15s ease, transform 0.15s ease;
}
.cr-report-card:hover {
  border-color: var(--dmp-accent, #2563eb);
  box-shadow: 0 4px 14px rgba(15, 23, 42, 0.06);
  transform: translateY(-1px);
}
.cr-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}
.cr-card-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.cr-card-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text, var(--color-text-1));
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.cr-card-desc {
  font-size: 12.5px;
  color: var(--dmp-text-secondary, var(--color-text-2));
  line-height: 1.5;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 36px;
}
.cr-card-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 11.5px;
  color: var(--dmp-text-secondary, var(--color-text-3));
}
.cr-meta-chip {
  padding: 2px 7px;
  border-radius: 4px;
  background: var(--dmp-surface-subtle, var(--color-fill-1));
  border: 1px solid var(--dmp-border, var(--color-border-2));
}
.cr-meta-time {
  margin-left: auto;
  font-variant-numeric: tabular-nums;
}
.cr-card-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  padding-top: 8px;
  border-top: 1px solid var(--dmp-border, var(--color-border-2));
}
.cr-list-table-card {
  padding: 10px 12px;
  background: var(--dmp-surface, var(--color-bg-2));
  border: 1px solid var(--dmp-border, var(--color-border-2));
  border-radius: 8px;
}
.cr-table-link {
  color: var(--dmp-text, var(--color-text-1));
  font-weight: 600;
  cursor: pointer;
}
.cr-table-link:hover {
  color: var(--dmp-accent, #2563eb);
}
.cr-table-muted {
  font-size: 12px;
  color: var(--dmp-text-secondary, var(--color-text-3));
}
</style>
