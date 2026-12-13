import { widgetRegistry } from '../core/registry';
import KpiCardWidget from './KpiCardWidget.vue';
import AdhocEmbedWidget from './AdhocEmbedWidget.vue';
import MarkdownWidget from './MarkdownWidget.vue';
import ChineseReportWidget from './ChineseReportWidget.vue';
import TabContainerWidget from './TabContainerWidget.vue';
import GeoMapWidget from './GeoMapWidget.vue';
import GaugeChartWidget from './GaugeChartWidget.vue';
import GlobalFilterWidget from './GlobalFilterWidget.vue';

let initialized = false;

/**
 * 注册内置看板插件（KPI / 即席分析嵌入 / 中国式报表嵌入 / 区域地图 / 仪表盘 / Tab 容器 / Markdown）。
 * 后续扩展漏斗、关系图等组件只需在此处追加 register() 调用。
 */
export function registerBuiltinDashboardWidgets() {
  if (initialized) return;
  initialized = true;

  widgetRegistry
    .register({
      type: 'kpi-card',
      name: 'KPI 指标卡',
      description: '大字指标值 + 单位缩放 + 趋势迷你折线，绑定语义指标或自助分析卡片',
      category: 'kpi',
      badge: '指标',
      defaultSize: { w: 4, h: 2, minW: 2, minH: 2 },
      defaultDataSource: () => ({ kind: 'SAVED_APP', refId: 'app_daily_gmv_trend' }),
      defaultProps: () => ({
        metricField: 'pay_amount',
        aggMode: 'sum',
        prefix: '¥',
        suffix: '',
        scale: 10000,
        decimals: 2,
        subtitle: '指标汇总说明',
        accentColor: '#165dff',
        showSparkline: true,
      }),
      capabilities: {
        supportsDataSource: true,
        supportsRefresh: true,
        supportsOpenAdhoc: true,
        supportsOpenApi: true,
      },
      renderer: KpiCardWidget,
    })
    .register({
      type: 'gauge-chart',
      name: '目标仪表盘',
      description: '弧形进度环 / 经典三段刻度表盘，实时呈现 KPI 目标达成率与健康区间',
      category: 'kpi',
      badge: '仪表盘',
      defaultSize: { w: 4, h: 3, minW: 3, minH: 3 },
      defaultDataSource: () => ({ kind: 'SAVED_APP', refId: 'app_daily_gmv_trend' }),
      defaultProps: () => ({
        metricField: 'pay_amount',
        aggMode: 'sum',
        gaugeStyle: 'ring',
        minValue: 0,
        targetValue: 0,
        warnPct: 60,
        goodPct: 85,
        scale: 10000,
        decimals: 1,
        prefix: '¥',
        suffix: '万',
        subtitle: '月度业绩达成监控',
      }),
      capabilities: {
        supportsDataSource: true,
        supportsRefresh: true,
        supportsOpenAdhoc: true,
        supportsOpenApi: true,
      },
      renderer: GaugeChartWidget,
    })
    .register({
      type: 'geo-map',
      name: '中国区域地图',
      description: '离线内置中国七大区热力与涟漪气泡地图，支持省区自动归属与点击跨图联动',
      category: 'chart',
      badge: '地图',
      defaultSize: { w: 6, h: 4, minW: 4, minH: 3 },
      defaultDataSource: () => ({ kind: 'SAVED_APP', refId: 'app_region_aov_compare' }),
      defaultProps: () => ({
        regionField: 'region_name',
        metricField: 'pay_amount',
        mapStyle: 'bubble',
        colorTheme: 'blue',
        scale: 10000,
        decimals: 2,
        prefix: '¥',
        suffix: '万',
        roam: false,
        showRankList: true,
      }),
      capabilities: {
        supportsDataSource: true,
        supportsRefresh: true,
        supportsOpenAdhoc: true,
        supportsOpenApi: true,
      },
      renderer: GeoMapWidget,
    })
    .register({
      type: 'adhoc-embed',
      name: '自助分析嵌入',
      description: '直接复用 OlapChartPanel (10 种 ECharts) 与 OlapPivotTable 多维透视表',
      category: 'embed',
      badge: 'OLAP',
      defaultSize: { w: 6, h: 4, minW: 4, minH: 3 },
      defaultDataSource: () => ({ kind: 'SAVED_APP', refId: 'app_region_aov_compare' }),
      defaultProps: () => ({
        displayMode: 'chart',
        chartKind: 'bar',
        compactToolbar: true,
      }),
      capabilities: {
        supportsDataSource: true,
        supportsRefresh: true,
        supportsOpenAdhoc: true,
        supportsOpenApi: true,
      },
      renderer: AdhocEmbedWidget,
    })
    .register({
      type: 'chinese-report',
      name: '电子表格嵌入',
      description: '嵌入已发布的电子表格，支持多 Sheet、斜线表头、钻取、迷你条形图与导出',
      category: 'embed',
      badge: '报表',
      defaultSize: { w: 12, h: 5, minW: 4, minH: 3 },
      defaultDataSource: () => ({ kind: 'REPORT_DEF', refId: '', shortCode: '' }),
      defaultProps: () => ({
        sheetIndex: 0,
        pageSize: 30,
        showToolbar: true,
        showExport: true,
        compactDensity: true,
      }),
      capabilities: {
        supportsDataSource: true,
        supportsRefresh: true,
      },
      renderer: ChineseReportWidget,
    })
    .register({
      type: 'tab-container',
      name: 'Tab 页签容器',
      description: '可拖拽进画布的局部多页签容器，支持同区域切换图表/透视表/报表，单页签自动隐藏页签栏',
      category: 'container',
      badge: 'Tab容器',
      defaultSize: { w: 12, h: 5, minW: 4, minH: 3 },
      defaultDataSource: () => ({ kind: 'STATIC' }),
      defaultProps: () => ({
        hideHeaderWhenSingleTab: true,
        tabs: [
          { id: `tab_${Date.now()}_1`, title: '页签 1', widget: null },
          { id: `tab_${Date.now()}_2`, title: '页签 2', widget: null },
        ],
      }),
      capabilities: {
        supportsDataSource: false,
        supportsRefresh: true,
      },
      renderer: TabContainerWidget,
    })
    .register({
      type: 'global-filter',
      name: '下拉多选筛选',
      description: '可拖拽进画布的维度筛选器，支持下拉多选/单选/胶囊平铺与全选清空，实时联动全看板',
      category: 'filter',
      badge: '筛选',
      defaultSize: { w: 4, h: 2, minW: 3, minH: 1 },
      defaultDataSource: () => ({ kind: 'STATIC' }),
      defaultProps: () => ({
        filterKind: 'dim-select',
        dim: 'region_name',
        modelCode: 'sm_trade_order',
        selectMode: 'multi',
        placeholder: '请选择大区（支持多选）',
      }),
      capabilities: {
        supportsDataSource: false,
        supportsRefresh: false,
      },
      renderer: GlobalFilterWidget,
    })
    .register({
      type: 'date-range-filter',
      name: '日期范围筛选',
      description: '可拖拽进画布的日期范围选择器，内置近7天/近30天/本月/本季/本年快捷区间，联动全看板',
      category: 'filter',
      badge: '日期',
      defaultSize: { w: 5, h: 2, minW: 4, minH: 1 },
      defaultDataSource: () => ({ kind: 'STATIC' }),
      defaultProps: () => ({
        filterKind: 'date-range',
        showPresets: true,
      }),
      capabilities: {
        supportsDataSource: false,
        supportsRefresh: false,
      },
      renderer: GlobalFilterWidget,
    })
    .register({
      type: 'markdown-text',
      name: 'Markdown 文本卡',
      description: '用于经营复盘结论、指标口径注释与分区说明',
      category: 'content',
      badge: '文本',
      defaultSize: { w: 4, h: 3, minW: 3, minH: 2 },
      defaultDataSource: () => ({ kind: 'STATIC' }),
      defaultProps: () => ({
        content: '### 业务解读\n- 在此输入 **关键结论** 与口径说明。\n> 点击右上角「配置」即可实时编辑内容。',
      }),
      capabilities: {
        supportsDataSource: false,
        supportsRefresh: false,
      },
      renderer: MarkdownWidget,
    });
}
