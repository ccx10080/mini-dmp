import { Message } from '@arco-design/web-vue';

export const UNIFIED_TYPE_CARDS = [
  { key: 'ALL', label: '全部资产', color: 'arcoblue' },
  { key: 'TABLE', label: '物理表', color: 'blue' },
  { key: 'METRIC', label: '语义指标', color: 'purple' },
  { key: 'MODEL', label: '语义模型', color: 'cyan' },
  { key: 'API', label: '开放 API', color: 'green' },
  { key: 'DASHBOARD', label: '业务看板', color: 'orange' },
  { key: 'REPORT', label: '电子表格', color: 'magenta' },
] as const;

export const LAYER_CARDS = [
  { code: 'ODS', label: '贴源层', color: 'gray' },
  { code: 'DWD', label: '明细层', color: 'arcoblue' },
  { code: 'DIM', label: '维度层', color: 'cyan' },
  { code: 'DWS', label: '汇总层', color: 'purple' },
  { code: 'ADS', label: '应用层', color: 'green' },
] as const;

export function buildTableUrn(schemaName?: string, tableName?: string): string {
  return `urn:dmp:table:${schemaName || ''}.${tableName || ''}`;
}

export function assetTypeColor(type?: string): string {
  const found = UNIFIED_TYPE_CARDS.find((c) => c.key === type);
  return found ? found.color : 'gray';
}

export function assetStatusColor(status?: string): string {
  const u = String(status || '').toUpperCase();
  if (u === 'PUBLISHED' || u === 'ACTIVE') return 'green';
  if (u === 'DRAFT') return 'orange';
  return 'gray';
}

export function layerColor(layer?: string): string {
  return LAYER_CARDS.find((l) => l.code === layer)?.color || 'blue';
}

export function secLevelColor(lv?: string): string {
  if (lv === 'L4') return 'red';
  if (lv === 'L3') return 'orange';
  if (lv === 'L2') return 'arcoblue';
  return 'gray';
}

export function certLabel(cert?: string): string {
  const u = String(cert || 'NONE').toUpperCase();
  if (u === 'OFFICIAL') return '官方权威';
  if (u === 'VERIFIED') return '已校验';
  if (u === 'DEPRECATED') return '待下线';
  return '未认证';
}

export function certColor(cert?: string): string {
  const u = String(cert || 'NONE').toUpperCase();
  if (u === 'OFFICIAL') return 'gold';
  if (u === 'VERIFIED') return 'green';
  if (u === 'DEPRECATED') return 'red';
  return 'gray';
}

export function commentTypeLabel(type?: string): string {
  const u = String(type || 'DISCUSSION').toUpperCase();
  if (u === 'QUESTION') return '口径疑问';
  if (u === 'DATA_ISSUE') return '数据异常';
  return '使用讨论';
}

export function commentTypeColor(type?: string): string {
  const u = String(type || 'DISCUSSION').toUpperCase();
  if (u === 'QUESTION') return 'orange';
  if (u === 'DATA_ISSUE') return 'red';
  return 'arcoblue';
}

export function accessLevelLabel(level?: string): string {
  const u = String(level || 'QUERY').toUpperCase();
  if (u === 'EXPORT') return '数据导出';
  if (u === 'API_CALL') return 'API 调用';
  if (u === 'MANAGE') return '管理维护';
  return '只读查询';
}

export function requestStatusLabel(status?: string): string {
  const u = String(status || 'PENDING').toUpperCase();
  if (u === 'APPROVED') return '已通过';
  if (u === 'REJECTED') return '已驳回';
  return '待审批';
}

export function requestStatusColor(status?: string): string {
  const u = String(status || 'PENDING').toUpperCase();
  if (u === 'APPROVED') return 'green';
  if (u === 'REJECTED') return 'red';
  return 'orangered';
}

export function lifecycleTierLabel(tier?: string): string {
  switch (String(tier || '').toUpperCase()) {
    case 'HOT':
      return '🔥 热资产';
    case 'WARM':
      return '🌤 温资产';
    case 'COLD':
      return '❄️ 冷资产';
    case 'ZOMBIE':
      return '💀 僵尸资产';
    case 'ARCHIVED':
      return '📦 已归档';
    default:
      return tier || '-';
  }
}

export function lifecycleTierColor(tier?: string): string {
  switch (String(tier || '').toUpperCase()) {
    case 'HOT':
      return 'orangered';
    case 'WARM':
      return 'arcoblue';
    case 'COLD':
      return 'cyan';
    case 'ZOMBIE':
      return 'red';
    case 'ARCHIVED':
      return 'gray';
    default:
      return 'gray';
  }
}

export function cockpitIssueLabel(code?: string): string {
  switch (code) {
    case 'MISSING_DESCRIPTION':
      return '缺少业务描述';
    case 'UNCERTIFIED':
      return '未认证';
    case 'UNTAGGED':
      return '未打标/术语';
    case 'NO_DQC_RULE':
      return '缺少 DQC';
    case 'ZOMBIE_ASSET':
      return '僵尸待清理';
    case 'DEPRECATED_ACTIVE':
      return '待下线未归档';
    default:
      return code || '';
  }
}

export function lifecycleActionLabel(act?: string): string {
  switch (act) {
    case 'MARK_DEPRECATED':
      return '标记待下线';
    case 'ARCHIVE':
      return '归档清理';
    case 'SET_TTL':
      return '设置 TTL';
    case 'KEEP_ACTIVE':
      return '保留激活';
    default:
      return act || '-';
  }
}

export function lifecycleActionColor(act?: string): string {
  switch (act) {
    case 'MARK_DEPRECATED':
      return 'orange';
    case 'ARCHIVE':
      return 'red';
    case 'SET_TTL':
      return 'arcoblue';
    case 'KEEP_ACTIVE':
      return 'green';
    default:
      return 'gray';
  }
}

export function changeTypeMeta(type?: string): { label: string; color: string } {
  switch (type) {
    case 'TABLE_ADDED':
      return { label: '新增表', color: 'green' };
    case 'TABLE_DROPPED':
      return { label: '缺失表', color: 'red' };
    case 'COLUMN_ADDED':
      return { label: '新增字段', color: 'arcoblue' };
    case 'COLUMN_REMOVED':
      return { label: '删除字段', color: 'red' };
    case 'COLUMN_TYPE_CHANGED':
      return { label: '类型变更', color: 'orange' };
    case 'COLUMN_NULLABLE_CHANGED':
      return { label: '可空性变更', color: 'gold' };
    default:
      return { label: type || '变更', color: 'gray' };
  }
}

export function formatTime(val?: string): string {
  if (!val) return '-';
  return String(val).replace('T', ' ').slice(0, 19);
}

export async function copyText(text: string, msg: string): Promise<void> {
  await navigator.clipboard.writeText(text);
  Message.success(msg);
}
