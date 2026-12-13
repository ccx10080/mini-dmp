import { dmpApi } from '../../../api/client';
import {
  buildMetricQueryPayload,
  type AdhocFilterItem,
  type SavedDataApp,
} from '../../../utils/dataAppsStore';
import type {
  DashboardRuntimeFilterContext,
  DashboardWidgetInstance,
  WidgetDataState,
} from './types';

/**
 * 将看板全局筛选器与跨图联动状态转换为中国式报表参数字典，
 * 供 REPORT_DEF 数据源在渲染和导出时保持口径一致。
 */
export function buildReportRuntimeParams(
  widget: DashboardWidgetInstance,
  runtimeFilters?: DashboardRuntimeFilterContext
): Record<string, any> {
  const params: Record<string, any> = {
    ...(widget.props?.staticParams || {}),
  };
  if (!runtimeFilters) return params;

  const listenGlobal = widget.linkage?.listenGlobalFilters !== false;
  const listenCross = widget.linkage?.listenCrossFilter !== false;
  const ignoreDims = new Set(widget.linkage?.ignoreDims || []);

  if (listenGlobal) {
    const gf = runtimeFilters.globalFilters;
    if (gf.startDate) {
      params.startDate = gf.startDate;
      params.start_date = gf.startDate;
    }
    if (gf.endDate) {
      params.endDate = gf.endDate;
      params.end_date = gf.endDate;
    }
    if (gf.datePreset && !gf.startDate && !gf.endDate) {
      params.datePreset = gf.datePreset;
    }
    for (const [dim, vals] of Object.entries(gf.dims || {})) {
      if (!vals?.length || ignoreDims.has(dim)) continue;
      params[dim] = vals.length === 1 ? vals[0] : vals.join(',');
    }
  }

  if (listenCross && runtimeFilters.crossFilters?.length) {
    for (const cf of runtimeFilters.crossFilters) {
      if (cf.sourceWidgetId === widget.id || ignoreDims.has(cf.dim)) continue;
      params[cf.dim] = cf.value;
    }
  }

  return params;
}

/**
 * 统一数据适配层：屏蔽 SAVED_APP / SEMANTIC_QUERY / REPORT_DEF / STATIC 数据源差异，
 * 自动叠加看板全局筛选器与跨图联动（Cross-filtering）条件，支持 AbortSignal 取消与同看板并发去重。
 */
export async function fetchWidgetData(
  widget: DashboardWidgetInstance,
  savedApps: SavedDataApp[],
  signal?: AbortSignal,
  inflightCache?: Map<string, Promise<{ rows: any[]; meta: any }>>,
  runtimeFilters?: DashboardRuntimeFilterContext
): Promise<WidgetDataState> {
  const ds = widget.dataSource;
  if (!ds || ds.kind === 'STATIC') {
    return { loading: false, rows: [], meta: null, resolvedApp: null };
  }

  // 中国式报表数据源（支持已发布短链优先，草稿 reportId 兜底）
  if (ds.kind === 'REPORT_DEF') {
    const shortCode = ds.shortCode?.trim();
    const reportId = ds.refId?.trim();
    if (!shortCode && !reportId) {
      return {
        loading: false,
        rows: [],
        meta: null,
        reportPage: null,
        error: '尚未绑定电子表格，请在编辑态点击「配置」选择已发布的电子表格',
      };
    }

    const reportParams = buildReportRuntimeParams(widget, runtimeFilters);
    const body = {
      params: reportParams,
      sheetIndex: Number(widget.props?.sheetIndex ?? 0),
      pageNo: 1,
      pageSize: Number(widget.props?.pageSize ?? 30),
    };

    const role = runtimeFilters?.viewerRole || 'admin';
    const reportHeaders = { 'X-User-Id': `dash_${role}`, 'X-User-Role': encodeURIComponent(role) };
    try {
      const page = shortCode
        ? await dmpApi.renderPublishedReport(shortCode, body, reportHeaders)
        : await dmpApi.renderReportDraft(reportId!, body, reportHeaders);
      return {
        loading: false,
        rows: [],
        reportPage: page,
        reportParams,
        meta: {
          durationMs: page?.durationMs,
          rowCount: page?.totalRows ?? page?.rows?.length ?? 0,
        },
      };
    } catch (e: any) {
      return {
        loading: false,
        rows: [],
        meta: null,
        reportPage: null,
        reportParams,
        error: e?.message || '电子表格渲染失败',
      };
    }
  }

  let payload: Record<string, any> | null = null;
  let resolvedApp: SavedDataApp | null = null;

  const listenGlobal = widget.linkage?.listenGlobalFilters !== false;
  const listenCross = widget.linkage?.listenCrossFilter !== false;
  const ignoreDims = new Set(widget.linkage?.ignoreDims || []);

  if (ds.kind === 'SAVED_APP') {
    resolvedApp = savedApps.find((a) => a.id === ds.refId) || null;
    if (!resolvedApp) {
      return {
        loading: false,
        rows: [],
        meta: null,
        resolvedApp: null,
        error: `未找到引用的自助分析卡片 (${ds.refId || '未绑定'})，请在配置面板重新选择`,
      };
    }

    const extraFilters: AdhocFilterItem[] = [];
    let startDate = resolvedApp.startDate;
    let endDate = resolvedApp.endDate;
    let dateRangePreset = resolvedApp.dateRangePreset;

    if (runtimeFilters && listenGlobal) {
      const gf = runtimeFilters.globalFilters;
      if (gf.startDate && gf.endDate) {
        startDate = gf.startDate;
        endDate = gf.endDate;
        dateRangePreset = undefined;
      } else if (gf.datePreset) {
        dateRangePreset = gf.datePreset;
        startDate = '';
        endDate = '';
      }
      for (const [dim, vals] of Object.entries(gf.dims || {})) {
        if (!vals?.length || ignoreDims.has(dim)) continue;
        extraFilters.push({
          dim,
          op: 'IN',
          value: vals.join(','),
          values: vals,
        });
      }
    }

    // 多条件叠加跨图联动：按 AND 叠加所有其他来源组件的联动条件，触发源组件自身保持全量
    if (listenCross && runtimeFilters?.crossFilters?.length) {
      for (const cf of runtimeFilters.crossFilters) {
        if (cf.sourceWidgetId === widget.id || ignoreDims.has(cf.dim)) continue;
        extraFilters.push({
          dim: cf.dim,
          op: 'EQ',
          value: cf.value,
          values: [cf.value],
        });
      }
    }

    payload = buildMetricQueryPayload({
      ...resolvedApp,
      startDate,
      endDate,
      dateRangePreset,
      filters: [...(resolvedApp.filters || []), ...extraFilters],
    });
  } else if (ds.kind === 'SEMANTIC_QUERY' && ds.queryPayload) {
    payload = { ...ds.queryPayload };
  }

  if (!payload) {
    return { loading: false, rows: [], meta: null, resolvedApp };
  }

  const role = runtimeFilters?.viewerRole || 'admin';
  const authHeaders: Record<string, string> = {
    'X-User-Id': `dash_${role}`,
    'X-User-Role': encodeURIComponent(role),
  };
  const cacheKey = `${role}::${JSON.stringify(payload)}`;
  try {
    let reqPromise = inflightCache?.get(cacheKey);
    if (!reqPromise) {
      reqPromise = dmpApi.queryMetrics(payload, authHeaders, signal);
      inflightCache?.set(cacheKey, reqPromise);
    }
    const res = await reqPromise;
    return {
      loading: false,
      rows: res.rows || [],
      meta: res.meta || null,
      resolvedApp,
    };
  } catch (e: any) {
    if (e?.name === 'AbortError') {
      return { loading: false, rows: [], meta: null, resolvedApp };
    }
    return {
      loading: false,
      rows: [],
      meta: null,
      resolvedApp,
      error: e?.message || '数据加载失败',
    };
  }
}
