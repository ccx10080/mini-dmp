import type { DashboardWidgetInstance, DashboardWidgetPlugin, WidgetCategory } from './types';

/**
 * 可扩展 Widget 插件注册中心（微内核核心）。
 * 新增任何图表、指标卡或业务嵌入组件只需实现 DashboardWidgetPlugin 并调用 register()。
 */
class WidgetRegistry {
  private readonly plugins = new Map<string, DashboardWidgetPlugin>();

  register(plugin: DashboardWidgetPlugin): this {
    this.plugins.set(plugin.type, plugin);
    return this;
  }

  get(type: string): DashboardWidgetPlugin | undefined {
    return this.plugins.get(type);
  }

  list(): DashboardWidgetPlugin[] {
    return Array.from(this.plugins.values());
  }

  listByCategory(category: WidgetCategory): DashboardWidgetPlugin[] {
    return this.list().filter((p) => p.category === category);
  }

  createInstance(
    type: string,
    overrides?: Partial<DashboardWidgetInstance>,
    existingWidgets: DashboardWidgetInstance[] = []
  ): DashboardWidgetInstance {
    const plugin = this.get(type);
    if (!plugin) {
      throw new Error(`未注册的看板组件类型: ${type}`);
    }
    const nextY = existingWidgets.reduce((max, w) => Math.max(max, (w.pos?.y || 0) + (w.pos?.h || 2)), 0);
    return {
      id: `w_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
      type: plugin.type,
      title: overrides?.title || plugin.name,
      pos: overrides?.pos || {
        x: 0,
        y: nextY,
        w: plugin.defaultSize.w,
        h: plugin.defaultSize.h,
      },
      dataSource: overrides?.dataSource ?? (plugin.defaultDataSource ? plugin.defaultDataSource() : { kind: 'STATIC' }),
      props: {
        ...plugin.defaultProps(),
        ...(overrides?.props || {}),
      },
    };
  }
}

export const widgetRegistry = new WidgetRegistry();
