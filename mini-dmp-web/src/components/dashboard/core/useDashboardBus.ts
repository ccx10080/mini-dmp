import { computed, inject, provide, reactive, ref, type ComputedRef, type InjectionKey, type Ref } from 'vue';
import type {
  CrossFilterState,
  DashboardRuntimeFilterContext,
  GlobalFilterState,
} from './types';

export interface DashboardBus {
  globalFilters: GlobalFilterState;
  crossFilters: Ref<CrossFilterState[]>;
  activeFilterCount: ComputedRef<number>;
  setDateFilter: (opts: { datePreset?: string; startDate?: string; endDate?: string }) => void;
  setDimFilter: (dim: string, values: string[]) => void;
  toggleCrossFilter: (payload: CrossFilterState) => void;
  removeCrossFilter: (sourceWidgetId: string, dim: string) => void;
  clearCrossFiltersByWidget: (widgetId: string) => void;
  clearCrossFilter: () => void;
  resetGlobalFilters: () => void;
  resetAllFilters: () => void;
  getRuntimeContext: () => DashboardRuntimeFilterContext;
}

const DASHBOARD_BUS_KEY: InjectionKey<DashboardBus> = Symbol('mini-dmp-dashboard-bus');

export function createDashboardBus(onFilterChange?: () => void): DashboardBus {
  const globalFilters = reactive<GlobalFilterState>({
    datePreset: '',
    startDate: '',
    endDate: '',
    dims: {},
  });

  const crossFilters = ref<CrossFilterState[]>([]);

  const activeFilterCount = computed(() => {
    let cnt = 0;
    if (globalFilters.datePreset || (globalFilters.startDate && globalFilters.endDate)) cnt += 1;
    for (const vals of Object.values(globalFilters.dims)) {
      if (Array.isArray(vals) && vals.length > 0) cnt += 1;
    }
    cnt += crossFilters.value.length;
    return cnt;
  });

  function setDateFilter(opts: { datePreset?: string; startDate?: string; endDate?: string }) {
    if (opts.startDate && opts.endDate) {
      globalFilters.startDate = opts.startDate;
      globalFilters.endDate = opts.endDate;
      globalFilters.datePreset = '';
    } else if (opts.datePreset) {
      globalFilters.datePreset = opts.datePreset;
      globalFilters.startDate = '';
      globalFilters.endDate = '';
    } else {
      globalFilters.datePreset = '';
      globalFilters.startDate = '';
      globalFilters.endDate = '';
    }
    onFilterChange?.();
  }

  function setDimFilter(dim: string, values: string[]) {
    globalFilters.dims[dim] = Array.isArray(values) ? values.map(String).filter(Boolean) : [];
    onFilterChange?.();
  }

  /**
   * 支持多图多维度叠加联动：
   * - 同源同维度点击相同值：解除该联动条件；
   * - 同源同维度点击不同值：替换该组件的联动值；
   * - 不同组件/不同维度点击：叠加保留，实现多条件 AND 联动（如 大区=华东 且 渠道=APP）。
   */
  function toggleCrossFilter(payload: CrossFilterState) {
    const list = [...crossFilters.value];
    const sameIdx = list.findIndex(
      (cf) => cf.sourceWidgetId === payload.sourceWidgetId && cf.dim === payload.dim
    );
    if (sameIdx >= 0) {
      if (list[sameIdx].value === payload.value) {
        list.splice(sameIdx, 1);
      } else {
        list[sameIdx] = { ...payload };
      }
    } else {
      list.push({ ...payload });
    }
    crossFilters.value = list;
    onFilterChange?.();
  }

  function removeCrossFilter(sourceWidgetId: string, dim: string) {
    const next = crossFilters.value.filter(
      (cf) => !(cf.sourceWidgetId === sourceWidgetId && cf.dim === dim)
    );
    if (next.length === crossFilters.value.length) return;
    crossFilters.value = next;
    onFilterChange?.();
  }

  function clearCrossFiltersByWidget(widgetId: string) {
    const next = crossFilters.value.filter((cf) => cf.sourceWidgetId !== widgetId);
    if (next.length === crossFilters.value.length) return;
    crossFilters.value = next;
    onFilterChange?.();
  }

  function clearCrossFilter() {
    if (!crossFilters.value.length) return;
    crossFilters.value = [];
    onFilterChange?.();
  }

  function resetGlobalFilters() {
    globalFilters.datePreset = '';
    globalFilters.startDate = '';
    globalFilters.endDate = '';
    for (const k of Object.keys(globalFilters.dims)) {
      globalFilters.dims[k] = [];
    }
    onFilterChange?.();
  }

  function resetAllFilters() {
    globalFilters.datePreset = '';
    globalFilters.startDate = '';
    globalFilters.endDate = '';
    for (const k of Object.keys(globalFilters.dims)) {
      globalFilters.dims[k] = [];
    }
    crossFilters.value = [];
    onFilterChange?.();
  }

  function getRuntimeContext(): DashboardRuntimeFilterContext {
    const clonedDims: Record<string, string[]> = {};
    for (const [k, v] of Object.entries(globalFilters.dims)) {
      if (Array.isArray(v) && v.length) clonedDims[k] = [...v];
    }
    return {
      globalFilters: {
        datePreset: globalFilters.datePreset,
        startDate: globalFilters.startDate,
        endDate: globalFilters.endDate,
        dims: clonedDims,
      },
      crossFilters: crossFilters.value.map((cf) => ({ ...cf })),
    };
  }

  const bus: DashboardBus = {
    globalFilters,
    crossFilters,
    activeFilterCount,
    setDateFilter,
    setDimFilter,
    toggleCrossFilter,
    removeCrossFilter,
    clearCrossFiltersByWidget,
    clearCrossFilter,
    resetGlobalFilters,
    resetAllFilters,
    getRuntimeContext,
  };

  provide(DASHBOARD_BUS_KEY, bus);
  return bus;
}

export function useDashboardBus(): DashboardBus | null {
  return inject(DASHBOARD_BUS_KEY, null);
}
