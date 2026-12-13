<template>
  <a-drawer
    :visible="visible"
    width="min(420px, 94vw)"
    :title="widget ? `${isChildWidget ? '页签子组件配置' : '组件配置'} · ${widget.title}` : '组件配置'"
    unmount-on-close
    @cancel="emit('close')"
    @ok="applyChanges"
  >
    <a-form v-if="draft" :model="draft" layout="vertical" size="small">
      <a-form-item label="组件标题">
        <a-input v-model="draft.title" placeholder="输入卡片显示标题" />
      </a-form-item>

      <a-row v-if="!isChildWidget" :gutter="10">
        <a-col :span="12">
          <a-form-item label="宽度（12 列栅格）">
            <a-input-number v-model="draft.pos.w" :min="2" :max="12" style="width: 100%" />
          </a-form-item>
        </a-col>
        <a-col :span="12">
          <a-form-item label="高度（行数）">
            <a-input-number v-model="draft.pos.h" :min="1" :max="10" style="width: 100%" />
          </a-form-item>
        </a-col>
      </a-row>

      <!-- 数据源绑定（中国式报表） -->
      <template v-if="draft.type === 'chinese-report'">
        <a-divider orientation="left" style="margin: 12px 0">电子表格绑定</a-divider>
        <a-form-item label="选择已发布或草稿电子表格">
          <a-select
            :model-value="draft.dataSource?.refId || draft.dataSource?.shortCode"
            placeholder="选择要嵌入的电子表格"
            allow-search
            @update:model-value="onSelectReport"
          >
            <a-option
              v-for="r in sortedReports"
              :key="r.reportId"
              :value="r.reportId"
            >
              <span>{{ r.name }}</span>
              <span style="color: #86909c; font-size: 11px; margin-left: 6px">
                [{{ r.status === 'PUBLISHED' ? `已发布 #${r.shortCode}` : '草稿' }}]
              </span>
            </a-option>
          </a-select>
        </a-form-item>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="默认 Sheet 索引">
              <a-input-number v-model="draft.props.sheetIndex" :min="0" :max="20" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="每页渲染行数">
              <a-input-number v-model="draft.props.pageSize" :min="10" :max="200" :step="10" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="10">
          <a-col :span="8">
            <a-form-item label="顶部工具栏">
              <a-switch v-model="draft.props.showToolbar" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="快捷导出">
              <a-switch v-model="draft.props.showExport" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="紧凑行高">
              <a-switch v-model="draft.props.compactDensity" />
            </a-form-item>
          </a-col>
        </a-row>
      </template>

      <!-- 数据源绑定（KPI / 即席嵌入） -->
      <template v-else-if="plugin?.capabilities.supportsDataSource">
        <a-divider orientation="left" style="margin: 12px 0">数据源绑定</a-divider>
        <a-form-item label="绑定自助分析卡片（SavedDataApp）">
          <a-select
            :model-value="draft.dataSource?.refId"
            placeholder="选择已保存的自助分析"
            @update:model-value="onSelectApp"
          >
            <a-option v-for="app in savedApps" :key="app.id" :value="app.id">
              {{ app.name }} ({{ app.modelCode }})
            </a-option>
          </a-select>
        </a-form-item>
      </template>

      <!-- KPI 指标卡专有配置 -->
      <template v-if="draft.type === 'kpi-card'">
        <a-divider orientation="left" style="margin: 12px 0">KPI 指标配置</a-divider>
        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="指标字段">
              <a-select v-model="draft.props.metricField" allow-create placeholder="选择或输入指标列">
                <a-option v-for="m in selectedAppMetrics" :key="m" :value="m">{{ m }}</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="聚合方式">
              <a-select v-model="draft.props.aggMode">
                <a-option value="sum">求和 (SUM)</a-option>
                <a-option value="avg">均值 (AVG)</a-option>
                <a-option value="max">最大值 (MAX)</a-option>
                <a-option value="min">最小值 (MIN)</a-option>
                <a-option value="first">首行</a-option>
                <a-option value="last">末行</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="数量级缩放">
              <a-select v-model="draft.props.scale">
                <a-option :value="1">原值 (×1)</a-option>
                <a-option :value="1000">千 (K)</a-option>
                <a-option :value="10000">万 (10⁴)</a-option>
                <a-option :value="1000000">百万 (M)</a-option>
                <a-option :value="100000000">亿 (10⁸)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="小数位数">
              <a-input-number v-model="draft.props.decimals" :min="0" :max="4" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="前缀">
              <a-input v-model="draft.props.prefix" placeholder="如 ¥" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="后缀">
              <a-input v-model="draft.props.suffix" placeholder="如 笔 / %" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="副标题说明">
          <a-input v-model="draft.props.subtitle" placeholder="简短描述口径或统计周期" />
        </a-form-item>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="强调色">
              <a-select v-model="draft.props.accentColor">
                <a-option value="#165dff">科技蓝 (#165dff)</a-option>
                <a-option value="#0fc6c2">青碧绿 (#0fc6c2)</a-option>
                <a-option value="#722ed1">星云紫 (#722ed1)</a-option>
                <a-option value="#ff7d00">活力橙 (#ff7d00)</a-option>
                <a-option value="#00b42a">增长绿 (#00b42a)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="迷你趋势图">
              <a-switch v-model="draft.props.showSparkline" />
            </a-form-item>
          </a-col>
        </a-row>
      </template>

      <!-- 即席分析嵌入专有配置 -->
      <template v-if="draft.type === 'adhoc-embed'">
        <a-divider orientation="left" style="margin: 12px 0">自助分析展示配置</a-divider>
        <a-form-item label="默认展示形态">
          <a-radio-group v-model="draft.props.displayMode" type="button">
            <a-radio value="chart">ECharts 图表</a-radio>
            <a-radio value="pivot">二维交叉透视表</a-radio>
          </a-radio-group>
        </a-form-item>

        <a-form-item v-if="draft.props.displayMode !== 'pivot'" label="默认图表类型">
          <a-select v-model="draft.props.chartKind">
            <a-option value="bar">分组柱状图</a-option>
            <a-option value="bar_stack">堆叠柱状图</a-option>
            <a-option value="hbar">水平条形图</a-option>
            <a-option value="line">多系列折线图</a-option>
            <a-option value="area">堆叠面积图</a-option>
            <a-option value="donut">环形占比图</a-option>
            <a-option value="combo">双轴柱折组合</a-option>
            <a-option value="funnel">转化漏斗图</a-option>
            <a-option value="heatmap">矩阵热力图</a-option>
          </a-select>
        </a-form-item>

        <a-form-item label="精简内部工具栏（推荐开启，保持看板清爽）">
          <a-switch v-model="draft.props.compactToolbar" />
        </a-form-item>
      </template>

      <!-- 目标仪表盘专有配置 -->
      <template v-if="draft.type === 'gauge-chart'">
        <a-divider orientation="left" style="margin: 12px 0">仪表盘配置</a-divider>
        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="指标字段">
              <a-select v-model="draft.props.metricField" allow-create placeholder="选择或输入指标列">
                <a-option v-for="m in selectedAppMetrics" :key="m" :value="m">{{ m }}</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="聚合方式">
              <a-select v-model="draft.props.aggMode">
                <a-option value="sum">求和 (SUM)</a-option>
                <a-option value="avg">均值 (AVG)</a-option>
                <a-option value="max">最大值 (MAX)</a-option>
                <a-option value="min">最小值 (MIN)</a-option>
                <a-option value="first">首行</a-option>
                <a-option value="last">末行</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="表盘样式">
          <a-radio-group v-model="draft.props.gaugeStyle" type="button">
            <a-radio value="ring">弧形进度环</a-radio>
            <a-radio value="dial">三段刻度指针表盘</a-radio>
          </a-radio-group>
        </a-form-item>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="目标满刻度值（0=自动）">
              <a-input-number v-model="draft.props.targetValue" :min="0" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="数量级缩放">
              <a-select v-model="draft.props.scale">
                <a-option :value="1">原值 (×1)</a-option>
                <a-option :value="1000">千 (K)</a-option>
                <a-option :value="10000">万 (10⁴)</a-option>
                <a-option :value="1000000">百万 (M)</a-option>
                <a-option :value="100000000">亿 (10⁸)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="警戒阈值 (%)">
              <a-input-number v-model="draft.props.warnPct" :min="1" :max="95" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="达标阈值 (%)">
              <a-input-number v-model="draft.props.goodPct" :min="5" :max="100" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="10">
          <a-col :span="8">
            <a-form-item label="前缀">
              <a-input v-model="draft.props.prefix" placeholder="如 ¥" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="后缀">
              <a-input v-model="draft.props.suffix" placeholder="如 万 / %" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="小数位">
              <a-input-number v-model="draft.props.decimals" :min="0" :max="4" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="底部副标题">
          <a-input v-model="draft.props.subtitle" placeholder="如 月度业绩达成监控" />
        </a-form-item>
      </template>

      <!-- 中国区域地图专有配置 -->
      <template v-if="draft.type === 'geo-map'">
        <a-divider orientation="left" style="margin: 12px 0">中国区域地图配置</a-divider>
        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="区域维度字段">
              <a-select v-model="draft.props.regionField" allow-create placeholder="如 region_name">
                <a-option v-for="d in selectedAppDims" :key="d" :value="d">{{ d }}</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="热力指标字段">
              <a-select v-model="draft.props.metricField" allow-create placeholder="如 pay_amount">
                <a-option v-for="m in selectedAppMetrics" :key="m" :value="m">{{ m }}</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="地图呈现样式">
              <a-select v-model="draft.props.mapStyle">
                <a-option value="bubble">热力填色 + 涟漪气泡</a-option>
                <a-option value="choropleth">纯热力填色</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="配色主题">
              <a-select v-model="draft.props.colorTheme">
                <a-option value="blue">科技蓝</a-option>
                <a-option value="teal">青碧绿</a-option>
                <a-option value="amber">暖阳橙</a-option>
                <a-option value="purple">星云紫</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="数量级缩放">
              <a-select v-model="draft.props.scale">
                <a-option :value="1">原值 (×1)</a-option>
                <a-option :value="1000">千 (K)</a-option>
                <a-option :value="10000">万 (10⁴)</a-option>
                <a-option :value="1000000">百万 (M)</a-option>
                <a-option :value="100000000">亿 (10⁸)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="小数位数">
              <a-input-number v-model="draft.props.decimals" :min="0" :max="4" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="前缀">
              <a-input v-model="draft.props.prefix" placeholder="如 ¥" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="后缀">
              <a-input v-model="draft.props.suffix" placeholder="如 万 / 笔" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="右侧区域排行榜">
              <a-switch v-model="draft.props.showRankList" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="滚轮缩放与拖拽漫游">
              <a-switch v-model="draft.props.roam" />
            </a-form-item>
          </a-col>
        </a-row>
      </template>

      <!-- 全局筛选器组件专有配置（下拉多选 / 日期范围） -->
      <template v-if="draft.type === 'global-filter' || draft.type === 'date-range-filter'">
        <a-divider orientation="left" style="margin: 12px 0">全局筛选组件配置</a-divider>
        <a-form-item label="筛选器类型">
          <a-radio-group v-model="draft.props.filterKind" type="button">
            <a-radio value="dim-select">维度下拉筛选</a-radio>
            <a-radio value="date-range">日期范围选择</a-radio>
          </a-radio-group>
        </a-form-item>

        <template v-if="draft.props.filterKind === 'date-range'">
          <a-form-item label="展示底部快捷时间胶囊（近7天/近30天/本月/本季/本年）">
            <a-switch v-model="draft.props.showPresets" />
          </a-form-item>
        </template>

        <template v-else>
          <a-row :gutter="10">
            <a-col :span="12">
              <a-form-item label="绑定维度字段">
                <a-select v-model="draft.props.dim" allow-create placeholder="如 region_name">
                  <a-option value="region_name">region_name (大区)</a-option>
                  <a-option value="channel">channel (渠道)</a-option>
                  <a-option value="order_status">order_status (订单状态)</a-option>
                  <a-option value="category_name">category_name (品类)</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="语义模型">
                <a-input v-model="draft.props.modelCode" placeholder="sm_trade_order" />
              </a-form-item>
            </a-col>
          </a-row>

          <a-form-item label="交互形态">
            <a-radio-group v-model="draft.props.selectMode" type="button">
              <a-radio value="multi">下拉多选</a-radio>
              <a-radio value="single">下拉单选</a-radio>
              <a-radio value="pills">胶囊平铺多选</a-radio>
            </a-radio-group>
          </a-form-item>

          <a-form-item label="占位提示文案">
            <a-input v-model="draft.props.placeholder" placeholder="例如：请选择大区（支持多选）" />
          </a-form-item>
        </template>
      </template>

      <!-- Tab 页签容器专有配置 -->
      <template v-if="draft.type === 'tab-container'">
        <a-divider orientation="left" style="margin: 12px 0">Tab 页签容器配置</a-divider>
        <a-form-item label="仅剩 1 个页签时，预览态自动隐藏内部页签栏">
          <a-switch
            :model-value="draft.props.hideHeaderWhenSingleTab !== false"
            @update:model-value="(v: any) => (draft!.props.hideHeaderWhenSingleTab = Boolean(v))"
          />
        </a-form-item>

        <a-form-item label="页签列表（支持改名、排序与增删）">
          <div style="display: flex; flex-direction: column; gap: 8px; width: 100%">
            <div
              v-for="(tab, idx) in draftTabs"
              :key="tab.id"
              style="display: flex; align-items: center; gap: 6px"
            >
              <a-input v-model="tab.title" size="small" placeholder="页签名称" style="flex: 1" />
              <a-tag size="small" :color="tab.widget ? 'arcoblue' : 'gray'" bordered>
                {{ tab.widget ? '已绑定' : '空' }}
              </a-tag>
              <a-button size="mini" :disabled="idx === 0" @click="moveDraftTab(idx, -1)">↑</a-button>
              <a-button size="mini" :disabled="idx === draftTabs.length - 1" @click="moveDraftTab(idx, 1)">↓</a-button>
              <a-button
                size="mini"
                status="danger"
                :disabled="draftTabs.length <= 1"
                @click="removeDraftTab(idx)"
              >
                ×
              </a-button>
            </div>
            <a-button size="mini" type="dashed" long @click="addDraftTab">+ 新增页签</a-button>
          </div>
        </a-form-item>
      </template>

      <!-- Markdown 文本卡专有配置 -->
      <template v-if="draft.type === 'markdown-text'">
        <a-divider orientation="left" style="margin: 12px 0">Markdown 文本内容</a-divider>
        <a-form-item label="支持标题 (#)、粗体 (**)、列表 (-) 与引用 (>)">
          <a-textarea v-model="draft.props.content" :auto-size="{ minRows: 8, maxRows: 16 }" />
        </a-form-item>
      </template>

      <!-- 条件预警与异常高亮规则（支持 KPI / 仪表盘 / 地图 / 即席图表） -->
      <template v-if="supportsAlertRules">
        <a-divider orientation="left" style="margin: 12px 0">条件预警与异常高亮</a-divider>
        <div style="display: flex; flex-direction: column; gap: 8px; margin-bottom: 10px">
          <div
            v-for="(rule, idx) in draftAlertRules"
            :key="rule.id"
            style="padding: 8px; border: 1px solid var(--dmp-border, #e5e6eb); border-radius: 6px; display: flex; flex-direction: column; gap: 6px; background: var(--dmp-surface-subtle, #f7f8fa)"
          >
            <div style="display: flex; align-items: center; justify-content: space-between; gap: 6px">
              <a-space size="mini">
                <a-switch
                  size="small"
                  :model-value="rule.enabled !== false"
                  @update:model-value="(v: any) => (rule.enabled = Boolean(v))"
                />
                <a-select v-model="rule.severity" size="mini" style="width: 96px">
                  <a-option value="critical">严重预警</a-option>
                  <a-option value="warning">异常预警</a-option>
                  <a-option value="success">达标高亮</a-option>
                </a-select>
              </a-space>
              <a-button size="mini" type="text" status="danger" @click="removeAlertRule(idx)">删除</a-button>
            </div>

            <div style="display: flex; align-items: center; gap: 6px">
              <a-select
                v-model="rule.metricField"
                size="mini"
                allow-create
                placeholder="默认主指标"
                style="flex: 1"
              >
                <a-option v-for="m in selectedAppMetrics" :key="m" :value="m">{{ m }}</a-option>
              </a-select>
              <a-select v-model="rule.aggMode" size="mini" style="width: 78px">
                <a-option value="sum">汇总</a-option>
                <a-option value="avg">均值</a-option>
                <a-option value="max">最大</a-option>
                <a-option value="min">最小</a-option>
                <a-option value="last">末行</a-option>
              </a-select>
            </div>

            <div style="display: flex; align-items: center; gap: 6px">
              <a-select v-model="rule.operator" size="mini" style="width: 76px">
                <a-option value="lt">&lt;</a-option>
                <a-option value="lte">≤</a-option>
                <a-option value="gt">&gt;</a-option>
                <a-option value="gte">≥</a-option>
                <a-option value="eq">=</a-option>
                <a-option value="neq">≠</a-option>
              </a-select>
              <a-input-number
                v-model="rule.threshold"
                size="mini"
                placeholder="阈值"
                style="flex: 1"
              />
            </div>

            <a-input
              v-model="rule.label"
              size="mini"
              placeholder="告警提示文案（如：日营收跌破红线）"
            />
          </div>

          <a-button size="mini" type="dashed" long @click="addAlertRule">
            + 添加条件预警规则
          </a-button>
        </div>
      </template>

      <!-- 筛选与跨图联动开关 -->
      <template v-if="plugin?.capabilities.supportsDataSource">
        <a-divider orientation="left" style="margin: 12px 0">筛选与跨图联动</a-divider>
        <a-row :gutter="10">
          <a-col :span="12">
            <a-form-item label="响应顶部全局筛选">
              <a-switch
                :model-value="draft.linkage?.listenGlobalFilters !== false"
                @update:model-value="(v: any) => patchLinkage({ listenGlobalFilters: Boolean(v) })"
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="响应其他图表联动">
              <a-switch
                :model-value="draft.linkage?.listenCrossFilter !== false"
                @update:model-value="(v: any) => patchLinkage({ listenCrossFilter: Boolean(v) })"
              />
            </a-form-item>
          </a-col>
        </a-row>
      </template>
    </a-form>
  </a-drawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { widgetRegistry } from '../core/registry';
import type {
  DashboardWidgetInstance,
  ReportSummaryItem,
  TabContainerItem,
  WidgetAlertRule,
} from '../core/types';
import type { SavedDataApp } from '../../../utils/dataAppsStore';

const props = defineProps<{
  visible: boolean;
  widget: DashboardWidgetInstance | null;
  savedApps: SavedDataApp[];
  reports?: ReportSummaryItem[];
  isChildWidget?: boolean;
}>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'save', updated: DashboardWidgetInstance): void;
}>();

const draft = ref<DashboardWidgetInstance | null>(null);

watch(
  () => [props.visible, props.widget],
  () => {
    if (props.visible && props.widget) {
      draft.value = JSON.parse(JSON.stringify(props.widget));
    } else {
      draft.value = null;
    }
  },
  { immediate: true }
);

const plugin = computed(() => (draft.value ? widgetRegistry.get(draft.value.type) : undefined));

const sortedReports = computed<ReportSummaryItem[]>(() => {
  const list = [...(props.reports || [])];
  return list.sort((a, b) => {
    const aPub = a.status === 'PUBLISHED' ? 0 : 1;
    const bPub = b.status === 'PUBLISHED' ? 0 : 1;
    return aPub - bPub;
  });
});

const draftTabs = computed<TabContainerItem[]>(() => {
  if (!draft.value || draft.value.type !== 'tab-container') return [];
  if (!Array.isArray(draft.value.props.tabs)) {
    draft.value.props.tabs = [];
  }
  return draft.value.props.tabs as TabContainerItem[];
});

function addDraftTab() {
  const list = draftTabs.value;
  list.push({
    id: `tab_${Date.now()}_${Math.random().toString(36).slice(2, 5)}`,
    title: `页签 ${list.length + 1}`,
    widget: null,
  });
}

function moveDraftTab(idx: number, delta: -1 | 1) {
  const list = draftTabs.value;
  const next = idx + delta;
  if (next < 0 || next >= list.length) return;
  const [item] = list.splice(idx, 1);
  list.splice(next, 0, item);
}

function removeDraftTab(idx: number) {
  const list = draftTabs.value;
  if (list.length <= 1) return;
  list.splice(idx, 1);
}

const selectedAppMetrics = computed(() => {
  const refId = draft.value?.dataSource?.refId;
  const app = props.savedApps.find((a) => a.id === refId);
  return app?.metrics || ['pay_amount', 'paid_order_cnt', 'aov'];
});

const selectedAppDims = computed(() => {
  const refId = draft.value?.dataSource?.refId;
  const app = props.savedApps.find((a) => a.id === refId);
  const dims = Array.from(new Set([...(app?.rowDims || []), ...(app?.colDims || [])]));
  return dims.length ? dims : ['region_name', 'channel', 'pay_date'];
});

function onSelectApp(appId: any) {
  if (!draft.value) return;
  draft.value.dataSource = { kind: 'SAVED_APP', refId: String(appId) };
  const app = props.savedApps.find((a) => a.id === String(appId));
  if (app && ['kpi-card', 'gauge-chart', 'geo-map'].includes(draft.value.type) && app.metrics?.length) {
    draft.value.props.metricField = app.metrics[0];
  }
  if (app && draft.value.type === 'geo-map') {
    const dims = [...(app.rowDims || []), ...(app.colDims || [])];
    const geoDim = dims.find((d) => /region|province|city|area/i.test(d)) || dims[0];
    if (geoDim) draft.value.props.regionField = geoDim;
  }
}

function onSelectReport(reportId: any) {
  if (!draft.value) return;
  const target = (props.reports || []).find((r) => r.reportId === String(reportId));
  draft.value.dataSource = {
    kind: 'REPORT_DEF',
    refId: target?.reportId || String(reportId),
    shortCode: target?.status === 'PUBLISHED' ? target.shortCode : '',
  };
  if (target?.name && (!draft.value.title || draft.value.title === '电子表格嵌入' || draft.value.title === '中国式报表嵌入')) {
    draft.value.title = target.name;
  }
}

const supportsAlertRules = computed(() =>
  Boolean(draft.value && ['kpi-card', 'gauge-chart', 'geo-map', 'adhoc-embed'].includes(draft.value.type))
);

const draftAlertRules = computed<WidgetAlertRule[]>(() => {
  if (!draft.value) return [];
  if (!Array.isArray(draft.value.props.alertRules)) {
    draft.value.props.alertRules = [];
  }
  return draft.value.props.alertRules as WidgetAlertRule[];
});

function addAlertRule() {
  if (!draft.value) return;
  const list = draftAlertRules.value;
  list.push({
    id: `alert_${Date.now()}_${Math.random().toString(36).slice(2, 5)}`,
    enabled: true,
    metricField: draft.value.props?.metricField || selectedAppMetrics.value[0] || '',
    aggMode: (draft.value.props?.aggMode as any) || 'sum',
    operator: 'lt',
    threshold: 100000,
    severity: 'warning',
    label: '',
  });
}

function removeAlertRule(idx: number) {
  draftAlertRules.value.splice(idx, 1);
}

function patchLinkage(patch: { listenGlobalFilters?: boolean; listenCrossFilter?: boolean }) {
  if (!draft.value) return;
  draft.value.linkage = {
    listenGlobalFilters: draft.value.linkage?.listenGlobalFilters !== false,
    listenCrossFilter: draft.value.linkage?.listenCrossFilter !== false,
    ...patch,
  };
}

function applyChanges() {
  if (!draft.value) return;
  emit('save', JSON.parse(JSON.stringify(draft.value)));
  emit('close');
}
</script>
