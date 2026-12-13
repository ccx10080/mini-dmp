<template>
  <div class="dmp-card shelf-card">
    <!-- 三列拖拽配置架：行维度 | 透视列 | 度量指标 -->
    <div class="shelf-grid-3">
      <!-- 行维度 -->
      <div
        class="shelf-box drop-zone"
        :class="{ 'drop-over': dragOverZone === 'rows' }"
        @dragover.prevent="emit('update:dragOverZone', 'rows')"
        @dragleave="emit('update:dragOverZone', '')"
        @drop="emit('drop-shelf', 'rows')"
      >
        <div class="shelf-box-head">
          <span class="shelf-box-title">行维度</span>
          <span v-if="olap.rowDims.length" class="shelf-count-badge">{{ olap.rowDims.length }}</span>
        </div>
        <div class="shelf-pills">
          <div
            v-for="(d, idx) in olap.rowDims"
            :key="d"
            draggable="true"
            class="bi-pill bi-pill-dim draggable-pill"
            @dragstart="emit('drag-start', $event, 'dim', d, 'rows', idx)"
            @dragover.prevent
            @drop.stop="emit('drop-pill', 'rows', idx)"
          >
            <span class="bi-pill-label" :title="dimNameMap[d] || d">{{ dimNameMap[d] || d }}</span>
            <button
              type="button"
              class="pill-sort-btn"
              :class="{ active: olap.orderBy === d }"
              :title="sortBtnTitle(d)"
              @click.stop="cycleSort(d)"
            >
              {{ olap.orderBy === d ? (olap.orderDir === 'ASC' ? '↑' : '↓') : '⇅' }}
            </button>
            <a-dropdown trigger="click">
              <button type="button" class="pill-icon-btn" title="更多操作" @click.stop>⋯</button>
              <template #content>
                <a-doption @click="moveDimTo(d, 'rows', 'cols')">移至透视列</a-doption>
                <a-doption @click="emit('add-filter', d)">设为筛选条件</a-doption>
              </template>
            </a-dropdown>
            <button type="button" class="pill-close-btn" title="移除" @click.stop="emit('toggle-row-dim', d)">×</button>
          </div>
          <span v-if="!olap.rowDims.length" class="shelf-placeholder">拖入维度，或点击左侧「行」</span>
        </div>
      </div>

      <!-- 透视列 -->
      <div
        class="shelf-box drop-zone"
        :class="{ 'drop-over': dragOverZone === 'cols' }"
        @dragover.prevent="emit('update:dragOverZone', 'cols')"
        @dragleave="emit('update:dragOverZone', '')"
        @drop="emit('drop-shelf', 'cols')"
      >
        <div class="shelf-box-head">
          <span class="shelf-box-title">透视列</span>
          <a-tooltip content="一键互换行维度与透视列">
            <a-button
              v-if="olap.rowDims.length || olap.colDims.length"
              size="small"
              type="text"
              class="shelf-head-btn"
              @click="transposeAxes"
            >
              ⇄ 行列转置
            </a-button>
          </a-tooltip>
        </div>
        <div class="shelf-pills">
          <div
            v-for="(d, idx) in olap.colDims"
            :key="d"
            draggable="true"
            class="bi-pill bi-pill-col draggable-pill"
            @dragstart="emit('drag-start', $event, 'dim', d, 'cols', idx)"
            @dragover.prevent
            @drop.stop="emit('drop-pill', 'cols', idx)"
          >
            <span class="bi-pill-label" :title="dimNameMap[d] || d">{{ dimNameMap[d] || d }}</span>
            <button
              type="button"
              class="pill-sort-btn"
              :class="{ active: olap.orderBy === d }"
              :title="sortBtnTitle(d)"
              @click.stop="cycleSort(d)"
            >
              {{ olap.orderBy === d ? (olap.orderDir === 'ASC' ? '↑' : '↓') : '⇅' }}
            </button>
            <a-dropdown trigger="click">
              <button type="button" class="pill-icon-btn" title="更多操作" @click.stop>⋯</button>
              <template #content>
                <a-doption @click="moveDimTo(d, 'cols', 'rows')">移至行维度</a-doption>
                <a-doption @click="emit('add-filter', d)">设为筛选条件</a-doption>
              </template>
            </a-dropdown>
            <button type="button" class="pill-close-btn" title="移除" @click.stop="emit('toggle-col-dim', d)">×</button>
          </div>
          <span v-if="!olap.colDims.length" class="shelf-placeholder">拖入维度生成二维交叉表</span>
        </div>
      </div>

      <!-- 度量指标 -->
      <div
        class="shelf-box drop-zone"
        :class="{ 'drop-over': dragOverZone === 'metrics' }"
        @dragover.prevent="emit('update:dragOverZone', 'metrics')"
        @dragleave="emit('update:dragOverZone', '')"
        @drop="emit('drop-shelf', 'metrics')"
      >
        <div class="shelf-box-head">
          <span class="shelf-box-title">度量指标</span>
          <a-button size="small" type="text" class="shelf-head-btn" @click="emit('open-adhoc-metric')">
            + 计算字段
          </a-button>
        </div>
        <div class="shelf-pills">
          <div
            v-for="m in olap.metrics"
            :key="m"
            class="bi-pill bi-pill-metric"
          >
            <span class="bi-pill-label" :title="metricHeaderPreview(m)">{{ metricHeaderPreview(m) }}</span>
            <button
              type="button"
              class="pill-sort-btn"
              :class="{ active: olap.orderBy === m }"
              :title="sortBtnTitle(m)"
              @click.stop="cycleSort(m)"
            >
              {{ olap.orderBy === m ? (olap.orderDir === 'ASC' ? '↑' : '↓') : '⇅' }}
            </button>
            <a-popover trigger="click" position="br" :content-style="{ width: '280px', padding: '14px' }">
              <button type="button" class="pill-icon-btn" title="设置单位、小数位与条件格式" @click.stop>⚙</button>
              <template #content>
                <div class="fmt-pop">
                  <div class="fmt-pop-head">
                    <span>{{ metricNameMap[m] || m }}</span>
                    <a-button size="small" type="text" @click="emit('reset-metric-format', m)">恢复默认</a-button>
                  </div>
                  <div class="fmt-row">
                    <span class="fmt-lbl">格式类型</span>
                    <a-select
                      :model-value="getFmt(m).type"
                      size="small"
                      style="width: 156px"
                      @update:model-value="(v: any) => patchFmt(m, { type: v })"
                    >
                      <a-option value="auto">自动推断</a-option>
                      <a-option value="number">纯数字</a-option>
                      <a-option value="currency">货币 (¥)</a-option>
                      <a-option value="percent">百分比 (%)</a-option>
                    </a-select>
                  </div>
                  <div class="fmt-row">
                    <span class="fmt-lbl">显示单位</span>
                    <a-select
                      :model-value="getFmt(m).scale"
                      size="small"
                      style="width: 156px"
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
                  <div class="fmt-row">
                    <span class="fmt-lbl">小数位数</span>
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
                  <div class="fmt-row">
                    <span class="fmt-lbl">条件格式</span>
                    <a-select
                      :model-value="getFmt(m).condFormat || 'none'"
                      size="small"
                      style="width: 156px"
                      @update:model-value="(v: any) => patchFmt(m, { condFormat: v })"
                    >
                      <a-option value="none">无</a-option>
                      <a-option value="heatmap">热力色阶</a-option>
                      <a-option value="databar">数据条</a-option>
                      <a-option value="traffic">红绿灯</a-option>
                    </a-select>
                  </div>
                  <div class="fmt-row">
                    <a-checkbox
                      :model-value="getFmt(m).useGrouping !== false"
                      @update:model-value="(v: any) => patchFmt(m, { useGrouping: Boolean(v) })"
                    >
                      <span style="font-size: 12.5px">千分位分隔</span>
                    </a-checkbox>
                    <a-checkbox
                      :model-value="Boolean(getFmt(m).showPct)"
                      @update:model-value="(v: any) => patchFmt(m, { showPct: Boolean(v) })"
                    >
                      <span style="font-size: 12.5px">显示占比 %</span>
                    </a-checkbox>
                  </div>
                </div>
              </template>
            </a-popover>
            <button type="button" class="pill-close-btn" title="移除" @click.stop="emit('toggle-metric', m)">×</button>
          </div>

          <div
            v-for="(am, idx) in (olap.adHocMetrics || [])"
            :key="'ah_' + am.code"
            class="bi-pill bi-pill-calc"
            :title="am.expr || `${am.aggType}(${am.field})`"
          >
            <span class="bi-pill-label">ƒ {{ metricHeaderPreview(am.code) }}</span>
            <button
              type="button"
              class="pill-sort-btn"
              :class="{ active: olap.orderBy === am.code }"
              :title="sortBtnTitle(am.code)"
              @click.stop="cycleSort(am.code)"
            >
              {{ olap.orderBy === am.code ? (olap.orderDir === 'ASC' ? '↑' : '↓') : '⇅' }}
            </button>
            <a-popover trigger="click" position="br" :content-style="{ width: '280px', padding: '14px' }">
              <button type="button" class="pill-icon-btn" title="设置该计算列格式" @click.stop>⚙</button>
              <template #content>
                <div class="fmt-pop">
                  <div class="fmt-pop-head">
                    <span>{{ am.label || am.code }}</span>
                    <a-button size="small" type="text" @click="emit('reset-metric-format', am.code)">恢复默认</a-button>
                  </div>
                  <div class="fmt-row">
                    <span class="fmt-lbl">格式类型</span>
                    <a-select
                      :model-value="getFmt(am.code).type"
                      size="small"
                      style="width: 156px"
                      @update:model-value="(v: any) => patchFmt(am.code, { type: v })"
                    >
                      <a-option value="auto">自动推断</a-option>
                      <a-option value="number">纯数字</a-option>
                      <a-option value="currency">货币 (¥)</a-option>
                      <a-option value="percent">百分比 (%)</a-option>
                    </a-select>
                  </div>
                  <div class="fmt-row">
                    <span class="fmt-lbl">显示单位</span>
                    <a-select
                      :model-value="getFmt(am.code).scale"
                      size="small"
                      style="width: 156px"
                      :disabled="getFmt(am.code).type === 'percent'"
                      @update:model-value="(v: any) => patchFmt(am.code, { scale: Number(v) as MetricScale })"
                    >
                      <a-option :value="1">原值 (×1)</a-option>
                      <a-option :value="1000">千 (K)</a-option>
                      <a-option :value="10000">万 (10⁴)</a-option>
                      <a-option :value="1000000">百万 (M)</a-option>
                      <a-option :value="100000000">亿 (10⁸)</a-option>
                    </a-select>
                  </div>
                  <div class="fmt-row">
                    <span class="fmt-lbl">小数位数</span>
                    <a-radio-group
                      :model-value="getFmt(am.code).decimals"
                      type="button"
                      size="small"
                      @update:model-value="(v: any) => patchFmt(am.code, { decimals: Number(v) })"
                    >
                      <a-radio :value="0">0</a-radio>
                      <a-radio :value="1">1</a-radio>
                      <a-radio :value="2">2</a-radio>
                      <a-radio :value="4">4</a-radio>
                    </a-radio-group>
                  </div>
                  <div class="fmt-row">
                    <a-checkbox
                      :model-value="getFmt(am.code).useGrouping !== false"
                      @update:model-value="(v: any) => patchFmt(am.code, { useGrouping: Boolean(v) })"
                    >
                      <span style="font-size: 12.5px">千分位分隔</span>
                    </a-checkbox>
                  </div>
                </div>
              </template>
            </a-popover>
            <button
              type="button"
              class="pill-icon-btn"
              title="沉淀为正式指标"
              @click.stop="emit('promote-adhoc-metric', am, idx)"
            >
              ↑
            </button>
            <button type="button" class="pill-close-btn" title="移除" @click.stop="emit('remove-adhoc-metric', idx)">×</button>
          </div>

          <span v-if="!olap.metrics.length && !(olap.adHocMetrics || []).length" class="shelf-placeholder">拖入或点击左侧指标</span>
        </div>
      </div>
    </div>

    <!-- 参数控制条：日期 + 筛选 + 直出排序控制 + 高级查询选项 -->
    <div class="olap-controls">
      <div class="olap-controls-left">
        <span class="ctrl-item">
          <span class="ctrl-label">日期</span>
          <a-range-picker
            v-model="dateRangeModel"
            size="small"
            allow-clear
            style="width: 232px"
            value-format="YYYY-MM-DD"
            :placeholder="['开始日期', '结束日期']"
          />
          <a-dropdown trigger="click">
            <a-button size="small">{{ datePresetLabel || '动态时间 ▾' }}</a-button>
            <template #content>
              <a-doption @click="emit('apply-date-preset', 'LAST_7D')">动态：近 7 天</a-doption>
              <a-doption @click="emit('apply-date-preset', 'LAST_30D')">动态：近 30 天</a-doption>
              <a-doption @click="emit('apply-date-preset', 'WTD')">动态：本周至今 (WTD)</a-doption>
              <a-doption @click="emit('apply-date-preset', 'MTD')">动态：本月至今 (MTD)</a-doption>
              <a-doption @click="emit('apply-date-preset', 'QTD')">动态：本季至今 (QTD)</a-doption>
              <a-doption @click="emit('apply-date-preset', 'YTD')">动态：本年至今 (YTD)</a-doption>
              <a-doption @click="emit('apply-date-preset', 'LAST_MONTH')">动态：上个自然月</a-doption>
              <a-doption @click="emit('apply-date-preset', 'nov')">示例：2026 年 11 月</a-doption>
              <a-doption @click="emit('apply-date-preset', 'all')">不限时间</a-doption>
            </template>
          </a-dropdown>
          <a-tag
            v-if="olap.dateRangePreset"
            size="medium"
            color="arcoblue"
            closable
            @close="emit('clear-date-preset')"
          >
            {{ datePresetLabel }}
          </a-tag>
        </span>

        <a-button size="small" type="dashed" @click="emit('add-filter', currentDimensions[0]?.dim_code || '')">
          + 维度筛选{{ olap.filters.length ? ` (${olap.filters.length})` : '' }}
        </a-button>
        <a-button size="small" type="dashed" @click="emit('add-having')">
          + 指标阈值{{ olap.having.length ? ` (${olap.having.length})` : '' }}
        </a-button>

        <a-popover trigger="click" position="bl" :content-style="{ width: '296px', padding: '14px' }">
          <a-button size="small" :type="advancedCount > 0 ? 'outline' : 'secondary'">
            查询选项{{ advancedCount > 0 ? ` (${advancedCount})` : '' }} ▾
          </a-button>
          <template #content>
            <div class="fmt-pop">
              <div class="fmt-row">
                <span class="fmt-lbl">时间粒度</span>
                <a-select v-model="olap.timeGranularity" size="small" allow-clear placeholder="默认不聚合" style="width: 170px">
                  <a-option value="day">按日</a-option>
                  <a-option value="week">按周</a-option>
                  <a-option value="month">按月</a-option>
                  <a-option value="quarter">按季</a-option>
                  <a-option value="year">按年</a-option>
                </a-select>
              </div>
              <div class="fmt-row">
                <span class="fmt-lbl">同环比对比</span>
                <a-select v-model="olap.compareType" size="small" allow-clear placeholder="无对比" style="width: 170px">
                  <a-option value="YOY">同比 YOY</a-option>
                  <a-option value="MOM">环比 MOM</a-option>
                  <a-option value="WOW">周环比 WOW</a-option>
                  <a-option value="DOD">日环比 DOD</a-option>
                </a-select>
              </div>
              <div class="fmt-row">
                <span class="fmt-lbl">返回行数</span>
                <a-select v-model="olap.limit" size="small" style="width: 170px">
                  <a-option :value="50">Top 50</a-option>
                  <a-option :value="100">Top 100</a-option>
                  <a-option :value="500">Top 500</a-option>
                  <a-option :value="2000">Top 2000</a-option>
                </a-select>
              </div>
            </div>
          </template>
        </a-popover>
      </div>

      <!-- 排序直出状态条（移出下拉框：可直接点选字段排序、翻转方向或清除） -->
      <div class="sort-direct-bar">
        <span class="ctrl-label">排序</span>
        <template v-if="olap.orderBy">
          <div class="active-sort-chip">
            <span class="active-sort-field">{{ sortFieldName(olap.orderBy) }}</span>
            <button
              type="button"
              class="sort-dir-toggle"
              :title="olap.orderDir === 'ASC' ? '当前升序，点击切换为降序' : '当前降序，点击切换为升序'"
              @click="toggleSortDir"
            >
              {{ olap.orderDir === 'ASC' ? '升序 ↑' : '降序 ↓' }}
            </button>
            <button type="button" class="sort-clear-btn" title="取消排序" @click="clearSort">×</button>
          </div>
        </template>
        <template v-else>
          <div class="quick-sort-chips">
            <button
              v-for="sf in quickSortCandidates"
              :key="'qs_' + sf.code"
              type="button"
              class="quick-sort-btn"
              :title="`按「${sf.label}」降序排序`"
              @click="setSort(sf.code, 'DESC')"
            >
              {{ sf.label }} ⇅
            </button>
            <span v-if="!quickSortCandidates.length" class="sort-empty-hint">点击字段或表头排序</span>
          </div>
        </template>
      </div>
    </div>

    <!-- 按需展开的复合筛选器 & 指标阈值条 -->
    <div v-if="olap.filters.length || olap.having.length" class="shelf-filters-inline">
      <a-radio-group
        v-if="olap.filters.length > 1"
        v-model="olap.filterLogic"
        type="button"
        size="small"
        @change="emit('schedule-query')"
      >
        <a-radio value="AND">且 AND</a-radio>
        <a-radio value="OR">或 OR</a-radio>
      </a-radio-group>

      <div v-for="(flt, idx) in olap.filters" :key="'f_' + idx" class="filter-pill">
        <a-select
          v-model="flt.dim"
          size="small"
          style="width: 110px"
          placeholder="维度"
          @change="emit('filter-dim-change', flt)"
        >
          <a-option v-for="dim in currentDimensions" :key="dim.dim_code" :value="dim.dim_code">
            {{ dim.dim_name || dim.dim_code }}
          </a-option>
        </a-select>
        <a-select
          v-model="flt.op"
          size="small"
          style="width: 90px"
          @change="emit('filter-op-change', flt)"
        >
          <a-option value="IN">属于</a-option>
          <a-option value="NOT_IN">排除</a-option>
          <a-option value="EQ">等于</a-option>
          <a-option value="NE">不等于</a-option>
          <a-option value="LIKE">包含</a-option>
          <a-option value="NOT_LIKE">不包含</a-option>
          <a-option value="BETWEEN">区间</a-option>
          <a-option value="IS_NULL">为空</a-option>
          <a-option value="IS_NOT_NULL">非空</a-option>
        </a-select>
        <template v-if="flt.op === 'IS_NULL' || flt.op === 'IS_NOT_NULL'">
          <span class="filter-eq" style="padding: 0 6px">无需填值</span>
        </template>
        <template v-else-if="flt.op === 'LIKE' || flt.op === 'NOT_LIKE'">
          <a-input
            v-model="flt.value"
            size="small"
            style="width: 144px"
            placeholder="输入关键词"
            @change="emit('sync-filter-text', flt)"
          />
        </template>
        <template v-else-if="flt.op === 'BETWEEN'">
          <a-input
            v-model="flt.value"
            size="small"
            style="width: 96px"
            placeholder="起始值"
            @change="emit('sync-filter-range', flt)"
          />
          <span class="filter-eq">~</span>
          <a-input
            v-model="flt.valEnd"
            size="small"
            style="width: 96px"
            placeholder="结束值"
            @change="emit('sync-filter-range', flt)"
          />
        </template>
        <a-select
          v-else
          v-model="flt.values"
          size="small"
          :multiple="flt.op === 'IN' || flt.op === 'NOT_IN'"
          allow-create
          allow-search
          :filter-option="false"
          :max-tag-count="2"
          style="min-width: 148px; max-width: 240px"
          placeholder="搜索/选值"
          @focus="emit('ensure-candidates', flt.dim)"
          @search="(kw: string) => emit('search-candidates', flt.dim, kw)"
          @change="emit('sync-filter-value', flt)"
        >
          <a-option v-for="v in (dimCandidates[flt.dim] || [])" :key="v" :value="v">{{ v }}</a-option>
        </a-select>
        <a-button size="small" type="text" status="danger" @click="emit('remove-filter', idx)">×</a-button>
      </div>

      <div v-for="(hv, idx) in olap.having" :key="'h_' + idx" class="filter-pill">
        <a-select v-model="hv.metric" size="small" style="width: 116px" placeholder="指标" @change="emit('schedule-query')">
          <a-option v-for="m in olap.metrics" :key="m" :value="m">{{ metricNameMap[m] || m }}</a-option>
        </a-select>
        <a-select v-model="hv.op" size="small" style="width: 64px" @change="emit('schedule-query')">
          <a-option value=">">&gt;</a-option>
          <a-option value=">=">&ge;</a-option>
          <a-option value="<">&lt;</a-option>
          <a-option value="<=">&le;</a-option>
          <a-option value="=">=</a-option>
        </a-select>
        <a-input-number v-model="hv.value" size="small" style="width: 96px" placeholder="阈值" @change="emit('schedule-query')" />
        <a-button size="small" type="text" status="danger" @click="emit('remove-having', idx)">×</a-button>
      </div>
    </div>

    <!-- 下钻面包屑条 -->
    <div v-if="drillStack.length" class="drill-bar">
      <span style="font-size: 12.5px; font-weight: 600; color: #2563eb">下钻路径：</span>
      <a-tag
        v-for="(step, idx) in drillStack"
        :key="idx"
        size="medium"
        color="arcoblue"
        bordered
        style="cursor: pointer"
        title="点击回退到此层级"
        @click="emit('drill-back-to', idx)"
      >
        {{ dimNameMap[step.dim] || step.dim }} = {{ step.val }}
      </a-tag>
      <a-button size="small" type="text" @click="emit('drill-back')">← 返回上一级</a-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import {
  DATE_PRESET_LABELS,
  DEFAULT_METRIC_FORMAT,
  formatMetricHeaderLabel,
  type DrillStep,
  type MetricFormatConfig,
  type MetricScale,
  type UiFilterItem,
  type UiHavingItem,
} from './olapTypes';

const props = defineProps<{
  olap: {
    rowDims: string[];
    colDims: string[];
    metrics: string[];
    adHocMetrics?: Array<{ code: string; label: string; aggType?: string; field?: string; expr?: string }>;
    filters: UiFilterItem[];
    filterLogic: 'AND' | 'OR';
    having: UiHavingItem[];
    startDate: string;
    endDate: string;
    dateRangePreset: string;
    timeGranularity?: string;
    compareType?: string;
    orderBy?: string;
    orderDir: string;
    limit: number;
  };
  currentDimensions: any[];
  dimNameMap: Record<string, string>;
  metricNameMap: Record<string, string>;
  metricUnitMap: Record<string, string>;
  metricFormats: Record<string, MetricFormatConfig>;
  dimCandidates: Record<string, string[]>;
  drillStack: DrillStep[];
  dragOverZone: string;
}>();

const emit = defineEmits<{
  (e: 'update:dragOverZone', val: string): void;
  (e: 'drag-start', event: DragEvent, kind: 'dim' | 'metric', code: string, from: string, fromIdx?: number): void;
  (e: 'drop-shelf', zone: 'rows' | 'cols' | 'metrics' | 'filters' | 'having'): void;
  (e: 'drop-pill', targetZone: 'rows' | 'cols', targetIdx: number): void;
  (e: 'toggle-row-dim', code: string): void;
  (e: 'toggle-col-dim', code: string): void;
  (e: 'toggle-metric', code: string): void;
  (e: 'open-adhoc-metric'): void;
  (e: 'remove-adhoc-metric', idx: number): void;
  (e: 'promote-adhoc-metric', am: { code: string; label: string; aggType?: string; field?: string; expr?: string }, idx: number): void;
  (e: 'update-metric-format', code: string, patch: Partial<MetricFormatConfig>): void;
  (e: 'reset-metric-format', code: string): void;
  (e: 'apply-date-preset', preset: 'LAST_7D' | 'LAST_30D' | 'WTD' | 'MTD' | 'QTD' | 'YTD' | 'LAST_MONTH' | 'nov' | 'all'): void;
  (e: 'clear-date-preset'): void;
  (e: 'add-filter', dimCode: string): void;
  (e: 'add-having'): void;
  (e: 'filter-dim-change', flt: UiFilterItem): void;
  (e: 'filter-op-change', flt: UiFilterItem): void;
  (e: 'sync-filter-value', flt: UiFilterItem): void;
  (e: 'sync-filter-text', flt: UiFilterItem): void;
  (e: 'sync-filter-range', flt: UiFilterItem): void;
  (e: 'remove-filter', idx: number): void;
  (e: 'remove-having', idx: number): void;
  (e: 'ensure-candidates', dimCode: string): void;
  (e: 'search-candidates', dimCode: string, kw: string): void;
  (e: 'drill-back'): void;
  (e: 'drill-back-to', idx: number): void;
  (e: 'schedule-query'): void;
}>();

function getFmt(code: string): MetricFormatConfig {
  return props.metricFormats[code] || DEFAULT_METRIC_FORMAT;
}

function patchFmt(code: string, patch: Partial<MetricFormatConfig>) {
  emit('update-metric-format', code, patch);
}

function metricHeaderPreview(code: string): string {
  const base = props.metricNameMap[code] || code;
  return formatMetricHeaderLabel(base, props.metricFormats[code], props.metricUnitMap[code]);
}

function moveDimTo(code: string, from: 'rows' | 'cols', to: 'rows' | 'cols') {
  if (from === to) return;
  if (from === 'rows') {
    props.olap.rowDims = props.olap.rowDims.filter((d) => d !== code);
    if (!props.olap.colDims.includes(code)) props.olap.colDims.push(code);
  } else {
    props.olap.colDims = props.olap.colDims.filter((d) => d !== code);
    if (!props.olap.rowDims.includes(code)) props.olap.rowDims.push(code);
  }
  emit('schedule-query');
}

function transposeAxes() {
  const prevRows = [...props.olap.rowDims];
  props.olap.rowDims = [...props.olap.colDims];
  props.olap.colDims = prevRows;
  emit('schedule-query');
}

function setSort(field: string, dir: 'ASC' | 'DESC') {
  props.olap.orderBy = field;
  props.olap.orderDir = dir;
  emit('schedule-query');
}

function cycleSort(field: string) {
  if (props.olap.orderBy !== field) {
    setSort(field, 'DESC');
  } else if (props.olap.orderDir === 'DESC') {
    setSort(field, 'ASC');
  } else {
    clearSort();
  }
}

function toggleSortDir() {
  if (!props.olap.orderBy) return;
  props.olap.orderDir = props.olap.orderDir === 'ASC' ? 'DESC' : 'ASC';
  emit('schedule-query');
}

function clearSort() {
  props.olap.orderBy = '';
  props.olap.orderDir = 'DESC';
  emit('schedule-query');
}

function sortFieldName(code: string): string {
  return props.metricNameMap[code] || props.dimNameMap[code] || code;
}

function sortBtnTitle(code: string): string {
  if (props.olap.orderBy !== code) return `点击按「${sortFieldName(code)}」降序排序`;
  return props.olap.orderDir === 'DESC' ? '当前降序，点击切换为升序' : '当前升序，点击取消排序';
}

const quickSortCandidates = computed(() => {
  const list: Array<{ code: string; label: string }> = [];
  for (const m of props.olap.metrics) {
    list.push({ code: m, label: props.metricNameMap[m] || m });
  }
  for (const d of props.olap.rowDims) {
    if (!list.some((x) => x.code === d)) {
      list.push({ code: d, label: props.dimNameMap[d] || d });
    }
  }
  return list.slice(0, 3);
});

const advancedCount = computed(() => {
  let n = 0;
  if (props.olap.timeGranularity) n++;
  if (props.olap.compareType) n++;
  if (props.olap.limit && props.olap.limit !== 500) n++;
  return n;
});

const datePresetLabel = computed(() =>
  props.olap.dateRangePreset ? DATE_PRESET_LABELS[props.olap.dateRangePreset] || props.olap.dateRangePreset : ''
);

const dateRangeModel = computed<string[]>({
  get: () => (props.olap.startDate && props.olap.endDate ? [props.olap.startDate, props.olap.endDate] : []),
  set: (val: string[]) => {
    props.olap.dateRangePreset = '';
    if (Array.isArray(val) && val.length === 2) {
      props.olap.startDate = val[0] || '';
      props.olap.endDate = val[1] || '';
    } else {
      props.olap.startDate = '';
      props.olap.endDate = '';
    }
    emit('schedule-query');
  },
});
</script>

<style scoped>
.shelf-card {
  padding: 12px 14px;
}
.shelf-grid-3 {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
.shelf-box {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 9px 11px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
  min-height: 66px;
  transition: background 0.15s ease, outline 0.15s ease;
}
.shelf-box-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  min-height: 22px;
}
.shelf-box-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
}
.shelf-count-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  color: var(--dmp-text-secondary);
}
.shelf-head-btn {
  height: 22px !important;
  padding: 0 6px !important;
  font-size: 12px !important;
}
.drop-zone.drop-over {
  background: rgba(37, 99, 235, 0.06);
  outline: 1.5px dashed #2563eb;
}
.draggable-pill {
  cursor: grab;
}
.shelf-pills {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.shelf-placeholder {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  opacity: 0.65;
}
.bi-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  height: 28px;
  padding: 0 5px 0 9px;
  border-radius: 6px;
  font-size: 12.5px;
  font-weight: 500;
  border: 1px solid transparent;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}
.bi-pill-dim {
  background: #eff6ff;
  border-color: #bfdbfe;
  color: #1d4ed8;
}
.bi-pill-col {
  background: #f5f3ff;
  border-color: #ddd6fe;
  color: #6d28d9;
}
.bi-pill-metric {
  background: #ecfdf5;
  border-color: #a7f3d0;
  color: #047857;
}
.bi-pill-calc {
  background: #fff7ed;
  border-color: #fed7aa;
  color: #c2410c;
}
.bi-pill-label {
  max-width: 140px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  margin-right: 2px;
}
.pill-sort-btn,
.pill-icon-btn,
.pill-close-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  background: transparent;
  color: inherit;
  cursor: pointer;
  width: 20px;
  height: 20px;
  border-radius: 4px;
  font-size: 12px;
  line-height: 1;
  transition: background 0.12s ease, opacity 0.12s ease;
}
.pill-sort-btn {
  opacity: 0.58;
  font-weight: 700;
}
.pill-sort-btn:hover {
  opacity: 1;
  background: rgba(15, 23, 42, 0.08);
}
.pill-sort-btn.active {
  opacity: 1;
  background: #2563eb;
  color: #ffffff;
}
.pill-icon-btn {
  opacity: 0.62;
}
.pill-icon-btn:hover,
.pill-close-btn:hover {
  opacity: 1;
  background: rgba(15, 23, 42, 0.08);
}
.pill-close-btn {
  opacity: 0.55;
  font-size: 14px;
}
.fmt-pop {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.fmt-pop-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  font-weight: 600;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--dmp-border);
}
.fmt-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.fmt-lbl {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
}
.olap-controls {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--dmp-border);
}
.olap-controls-left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.ctrl-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.ctrl-label {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
}
.sort-direct-bar {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.active-sort-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 6px 0 10px;
  border-radius: 6px;
  background: #eff6ff;
  border: 1px solid #93c5fd;
  color: #1d4ed8;
  font-size: 12.5px;
  font-weight: 500;
}
.active-sort-field {
  max-width: 140px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.sort-dir-toggle {
  border: none;
  background: #2563eb;
  color: #fff;
  border-radius: 4px;
  padding: 2px 7px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  line-height: 1.35;
}
.sort-dir-toggle:hover {
  background: #1d4ed8;
}
.sort-clear-btn {
  border: none;
  background: transparent;
  color: #1d4ed8;
  cursor: pointer;
  width: 20px;
  height: 20px;
  border-radius: 4px;
  font-size: 14px;
  line-height: 1;
}
.sort-clear-btn:hover {
  background: rgba(37, 99, 235, 0.12);
}
.quick-sort-chips {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.quick-sort-btn {
  height: 28px;
  padding: 0 9px;
  border-radius: 6px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
  color: var(--dmp-text);
  font-size: 12px;
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease, background 0.15s ease;
}
.quick-sort-btn:hover {
  border-color: #2563eb;
  color: #2563eb;
  background: #eff6ff;
}
.sort-empty-hint {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.shelf-filters-inline {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--dmp-border);
}
.filter-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 8px;
  border-radius: 7px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
}
.filter-eq {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
}
.drill-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin: 8px 0 0;
  padding: 7px 12px;
  border-radius: 7px;
  background: rgba(37, 99, 235, 0.06);
}
</style>
