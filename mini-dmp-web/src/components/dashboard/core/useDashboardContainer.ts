import { inject, provide, type ComputedRef, type InjectionKey, type Ref } from 'vue';
import type {
  DashboardDrillthroughRequest,
  DashboardTheme,
  DashboardWidgetInstance,
  ReportSummaryItem,
  WidgetDataState,
} from './types';
import type { SavedDataApp } from '../../../utils/dataAppsStore';

export interface DashboardContainerContext {
  editMode: ComputedRef<boolean>;
  theme: ComputedRef<DashboardTheme>;
  viewerRole: Ref<string>;
  widgetDataMap: Record<string, WidgetDataState>;
  savedApps: Ref<SavedDataApp[]>;
  reportList: Ref<ReportSummaryItem[]>;
  activeTabMap: Record<string, string>;
  ensureChildLoaded: (child: DashboardWidgetInstance, force?: boolean) => Promise<void>;
  configureChild: (containerId: string, tabId: string, child: DashboardWidgetInstance) => void;
  markDirty: () => void;
  openAdhoc: (app: SavedDataApp) => void;
  openApi: (appId: string) => void;
  openDrillthrough: (req: DashboardDrillthroughRequest) => void;
}

const DASHBOARD_CONTAINER_KEY: InjectionKey<DashboardContainerContext> = Symbol('dmp-dashboard-container');

export function provideDashboardContainer(ctx: DashboardContainerContext) {
  provide(DASHBOARD_CONTAINER_KEY, ctx);
}

export function useDashboardContainer(): DashboardContainerContext | null {
  return inject(DASHBOARD_CONTAINER_KEY, null);
}
