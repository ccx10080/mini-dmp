import { dmpApi } from '../../../api/client';

const dimCache = new Map<string, string[]>();

const FALLBACK_DIM_VALUES: Record<string, string[]> = {
  region_name: ['华东', '华北', '华南', '西南', '华中', '西北', '东北'],
  channel: ['APP', '小程序', 'Web', '线下门店'],
  order_status: ['PAID', 'COMPLETED', 'REFUNDED', 'PENDING'],
  category_name: ['数码家电', '服饰鞋包', '美妆个护', '食品生鲜', '家居百货'],
};

export const COMMON_FILTER_DIMS: Array<{ dim: string; label: string; modelCode: string }> = [
  { dim: 'region_name', label: '大区', modelCode: 'sm_trade_order' },
  { dim: 'channel', label: '渠道', modelCode: 'sm_trade_order' },
  { dim: 'order_status', label: '订单状态', modelCode: 'sm_trade_order' },
  { dim: 'category_name', label: '品类', modelCode: 'sm_trade_order' },
];

export function formatIsoDate(d: Date): string {
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, '0');
  const day = String(d.getDate()).padStart(2, '0');
  return `${y}-${m}-${day}`;
}

export function buildDateRangeShortcuts() {
  const today = () => {
    const now = new Date();
    return new Date(now.getFullYear(), now.getMonth(), now.getDate());
  };
  const shiftDays = (base: Date, delta: number) => {
    const d = new Date(base);
    d.setDate(d.getDate() + delta);
    return d;
  };
  return [
    {
      label: '近 7 天',
      value: () => {
        const end = today();
        return [shiftDays(end, -6), end];
      },
    },
    {
      label: '近 30 天',
      value: () => {
        const end = today();
        return [shiftDays(end, -29), end];
      },
    },
    {
      label: '本月至今',
      value: () => {
        const end = today();
        return [new Date(end.getFullYear(), end.getMonth(), 1), end];
      },
    },
    {
      label: '上月',
      value: () => {
        const now = today();
        const start = new Date(now.getFullYear(), now.getMonth() - 1, 1);
        const end = new Date(now.getFullYear(), now.getMonth(), 0);
        return [start, end];
      },
    },
    {
      label: '本年至今',
      value: () => {
        const end = today();
        return [new Date(end.getFullYear(), 0, 1), end];
      },
    },
  ];
}

export async function fetchDimensionOptions(dim: string, modelCode = 'sm_trade_order'): Promise<string[]> {
  const key = `${modelCode}::${dim}`;
  const cached = dimCache.get(key);
  if (cached) return cached;
  try {
    const res = await dmpApi.queryDimensionValues({
      modelCode,
      dimension: dim,
      limit: 100,
    });
    const items = (res.items || [])
      .map((it: any) => (typeof it === 'object' ? String(it.value ?? it[dim] ?? '') : String(it)))
      .filter(Boolean);
    const unique = Array.from(new Set(items));
    if (unique.length) {
      dimCache.set(key, unique);
      return unique;
    }
  } catch {
    // 离线或接口异常时回退内置常用选项
  }
  return FALLBACK_DIM_VALUES[dim] || [];
}
