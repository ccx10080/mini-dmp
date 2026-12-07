export type ExpandDir = 'none' | 'down' | 'right';

export interface CellAlertRule {
  enabled?: boolean;
  lowThreshold?: number;
  highThreshold?: number;
}

export interface CellStyle {
  bold?: boolean;
  align?: 'left' | 'center' | 'right';
  bg?: string;
  color?: string;
  fontSize?: number;
  format?: 'general' | 'number' | 'currency' | 'percent';
  diagonal?: boolean;
}

export interface ReportCell {
  value: string;
  rowSpan?: number;
  colSpan?: number;
  hidden?: boolean; // covered by a merged cell
  expand?: ExpandDir;
  mergeSame?: boolean;
  agg?: 'SUM' | 'AVG' | 'COUNT' | 'FIRST';
  style?: CellStyle;
  alert?: CellAlertRule;
}

export interface ReportDatasetDef {
  id: string;
  name: string;
  dsCode: string;
  sql: string;
}

export interface ChineseReportTemplate {
  id: string;
  name: string;
  orgName: string;
  periodLabel: string;
  author: string;
  rows: number;
  cols: number;
  datasets: ReportDatasetDef[];
  cells: Record<string, ReportCell>; // key: "r,c" (0-based)
  builtin?: boolean;
  updatedAt: string;
}

export interface RenderedCell {
  r: number;
  c: number;
  text: string;
  rawNum: number | null;
  rowSpan: number;
  colSpan: number;
  hidden: boolean;
  style: CellStyle;
  alertClass?: 'alert-low' | 'alert-high' | '';
}

const STORAGE_KEY = 'mini-dmp-chinese-reports-v1';

export function cellKey(r: number, c: number): string {
  return `${r},${c}`;
}

export function colIndexToLetter(c: number): string {
  let s = '';
  let n = c;
  while (n >= 0) {
    s = String.fromCharCode(65 + (n % 26)) + s;
    n = Math.floor(n / 26) - 1;
  }
  return s;
}

export function letterToColIndex(letters: string): number {
  let n = 0;
  for (let i = 0; i < letters.length; i++) {
    n = n * 26 + (letters.charCodeAt(i) - 64);
  }
  return n - 1;
}

export function cellRefLabel(r: number, c: number): string {
  return `${colIndexToLetter(c)}${r + 1}`;
}

export function createEmptyCell(): ReportCell {
  return { value: '', rowSpan: 1, colSpan: 1, expand: 'none', style: { align: 'left' } };
}

function buildBuiltinTemplates(): ChineseReportTemplate[] {
  // 模板 1：区域×渠道双向交叉经营月报（多级表头 + 横向扩展 + 纵向扩展 + 行列公式 + 达成率预警）
  const t1Cells: Record<string, ReportCell> = {
    '0,0': {
      value: '区域 × 渠道交易经营分析月报',
      rowSpan: 1,
      colSpan: 6,
      style: { bold: true, align: 'center', fontSize: 17, bg: '#f0f5ff', color: '#1d2129' },
    },
    '0,1': { value: '', hidden: true },
    '0,2': { value: '', hidden: true },
    '0,3': { value: '', hidden: true },
    '0,4': { value: '', hidden: true },
    '0,5': { value: '', hidden: true },

    '1,0': {
      value: '大区 \\ 渠道',
      rowSpan: 2,
      colSpan: 1,
      style: { bold: true, align: 'center', bg: '#e8f3ff', diagonal: true },
    },
    '1,1': {
      value: '各渠道支付实绩（横向动态扩展 →）',
      rowSpan: 1,
      colSpan: 1,
      style: { bold: true, align: 'center', bg: '#e8f3ff' },
    },
    '1,2': {
      value: '综合经营指标',
      rowSpan: 1,
      colSpan: 4,
      style: { bold: true, align: 'center', bg: '#f2e8ff' },
    },
    '1,3': { value: '', hidden: true },
    '1,4': { value: '', hidden: true },
    '1,5': { value: '', hidden: true },

    '2,0': { value: '', hidden: true },
    '2,1': {
      value: '${ds1.channel}',
      expand: 'right',
      style: { bold: true, align: 'center', bg: '#f7f8fa' },
    },
    '2,2': { value: '大区合计 (元)', style: { bold: true, align: 'center', bg: '#f7f8fa' } },
    '2,3': { value: '订单笔数', style: { bold: true, align: 'center', bg: '#f7f8fa' } },
    '2,4': { value: '月度目标 (元)', style: { bold: true, align: 'center', bg: '#f7f8fa' } },
    '2,5': { value: '目标达成率', style: { bold: true, align: 'center', bg: '#f7f8fa' } },

    '3,0': {
      value: '${ds1.region_name}',
      expand: 'down',
      mergeSame: true,
      style: { bold: true, align: 'left', bg: '#fafbfc' },
    },
    '3,1': {
      value: '${ds1.pay_amount}',
      agg: 'SUM',
      style: { align: 'right', format: 'number' },
    },
    '3,2': {
      value: '=SUM(B4)',
      style: { bold: true, align: 'right', format: 'currency', bg: '#f7faff' },
    },
    '3,3': {
      value: '${ds1.paid_order_cnt}',
      agg: 'SUM',
      style: { align: 'right', format: 'number' },
    },
    '3,4': {
      value: '5000',
      style: { align: 'right', format: 'currency' },
    },
    '3,5': {
      value: '=C4/E4',
      style: { bold: true, align: 'right', format: 'percent' },
      alert: { enabled: true, lowThreshold: 0.8, highThreshold: 1.0 },
    },

    '4,0': {
      value: '全平台总计',
      style: { bold: true, align: 'center', bg: '#e8f3ff', color: '#165dff' },
    },
    '4,1': {
      value: '=SUM(B4)',
      style: { bold: true, align: 'right', format: 'number', bg: '#f0f5ff' },
    },
    '4,2': {
      value: '=SUM(C4)',
      style: { bold: true, align: 'right', format: 'currency', bg: '#e8f3ff', color: '#165dff' },
    },
    '4,3': {
      value: '=SUM(D4)',
      style: { bold: true, align: 'right', format: 'number', bg: '#f0f5ff' },
    },
    '4,4': {
      value: '=SUM(E4)',
      style: { bold: true, align: 'right', format: 'currency', bg: '#f0f5ff' },
    },
    '4,5': {
      value: '=C5/E5',
      style: { bold: true, align: 'right', format: 'percent', bg: '#e8f3ff' },
      alert: { enabled: true, lowThreshold: 0.8, highThreshold: 1.0 },
    },
  };

  // 模板 2：多级分组纵向合并明细汇总表（纵向合并 + 客单价计算 + 占比 + 总计）
  const t2Cells: Record<string, ReportCell> = {
    '0,0': {
      value: '大区-渠道交易明细分组汇总表',
      rowSpan: 1,
      colSpan: 6,
      style: { bold: true, align: 'center', fontSize: 17, bg: '#f0f5ff' },
    },
    '0,1': { value: '', hidden: true },
    '0,2': { value: '', hidden: true },
    '0,3': { value: '', hidden: true },
    '0,4': { value: '', hidden: true },
    '0,5': { value: '', hidden: true },

    '1,0': { value: '销售大区', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
    '1,1': { value: '下单渠道', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
    '1,2': { value: '支付金额 (元)', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
    '1,3': { value: '支付订单数', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
    '1,4': { value: '平均客单价', style: { bold: true, align: 'center', bg: '#e8f3ff' } },
    '1,5': { value: '金额占比', style: { bold: true, align: 'center', bg: '#e8f3ff' } },

    '2,0': {
      value: '${ds1.region_name}',
      expand: 'down',
      mergeSame: true,
      style: { bold: true, align: 'center', bg: '#fafbfc' },
    },
    '2,1': {
      value: '${ds1.channel}',
      expand: 'down',
      style: { align: 'center' },
    },
    '2,2': { value: '${ds1.pay_amount}', agg: 'SUM', style: { align: 'right', format: 'currency' } },
    '2,3': { value: '${ds1.paid_order_cnt}', agg: 'SUM', style: { align: 'right', format: 'number' } },
    '2,4': { value: '=C3/D3', style: { align: 'right', format: 'currency' } },
    '2,5': { value: '=C3/$C$4', style: { align: 'right', format: 'percent' } },

    '3,0': {
      value: '总计',
      rowSpan: 1,
      colSpan: 2,
      style: { bold: true, align: 'center', bg: '#e8f3ff', color: '#165dff' },
    },
    '3,1': { value: '', hidden: true },
    '3,2': { value: '=SUM(C3)', style: { bold: true, align: 'right', format: 'currency', bg: '#e8f3ff', color: '#165dff' } },
    '3,3': { value: '=SUM(D3)', style: { bold: true, align: 'right', format: 'number', bg: '#f0f5ff' } },
    '3,4': { value: '=C4/D4', style: { bold: true, align: 'right', format: 'currency', bg: '#f0f5ff' } },
    '3,5': { value: '100.0%', style: { bold: true, align: 'right', bg: '#f0f5ff' } },
  };

  return [
    {
      id: 'rpt_region_channel_monthly',
      name: '区域×渠道经营分析月报',
      orgName: 'mini-dmp 经营分析中心',
      periodLabel: '2026年11月',
      author: 'data_team',
      rows: 6,
      cols: 6,
      datasets: [
        {
          id: 'ds1',
          name: '交易日汇总宽表',
          dsCode: 'ds_local_duckdb',
          sql: 'SELECT region_name, channel, SUM(pay_amount) AS pay_amount, SUM(paid_order_cnt) AS paid_order_cnt FROM dws.dws_trade_order_1d GROUP BY 1, 2 ORDER BY 1, 2',
        },
      ],
      cells: t1Cells,
      builtin: true,
      updatedAt: '2026-12-07',
    },
    {
      id: 'rpt_region_channel_group',
      name: '大区-渠道分组汇总明细表',
      orgName: 'mini-dmp 交易数据部',
      periodLabel: '2026年11月',
      author: 'data_team',
      rows: 5,
      cols: 6,
      datasets: [
        {
          id: 'ds1',
          name: '交易日汇总宽表',
          dsCode: 'ds_local_duckdb',
          sql: 'SELECT region_name, channel, SUM(pay_amount) AS pay_amount, SUM(paid_order_cnt) AS paid_order_cnt FROM dws.dws_trade_order_1d GROUP BY 1, 2 ORDER BY 1, 2',
        },
      ],
      cells: t2Cells,
      builtin: true,
      updatedAt: '2026-12-07',
    },
  ];
}

export function loadReportTemplates(): ChineseReportTemplate[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) {
      const defaults = buildBuiltinTemplates();
      localStorage.setItem(STORAGE_KEY, JSON.stringify(defaults));
      return defaults;
    }
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed) && parsed.length > 0) return parsed;
  } catch {
    // ignore
  }
  return buildBuiltinTemplates();
}

export function saveReportTemplate(tpl: ChineseReportTemplate): ChineseReportTemplate[] {
  const list = loadReportTemplates();
  const idx = list.findIndex((i) => i.id === tpl.id);
  if (idx >= 0) list[idx] = tpl;
  else list.unshift(tpl);
  localStorage.setItem(STORAGE_KEY, JSON.stringify(list));
  return list;
}

export function deleteReportTemplate(id: string): ChineseReportTemplate[] {
  const list = loadReportTemplates().filter((i) => i.id !== id);
  localStorage.setItem(STORAGE_KEY, JSON.stringify(list));
  return list;
}

function parseFieldBinding(val: string): { dsId: string; field: string } | null {
  const m = String(val || '').trim().match(/^\$\{([a-zA-Z0-9_]+)\.([a-zA-Z0-9_]+)\}$/);
  return m ? { dsId: m[1], field: m[2] } : null;
}

function formatCellValue(num: number, format?: CellStyle['format']): string {
  if (!Number.isFinite(num)) return '-';
  if (format === 'percent') return `${(num * 100).toFixed(1)}%`;
  if (format === 'currency') {
    return `¥${num.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
  }
  if (format === 'number') {
    return Number.isInteger(num) ? num.toLocaleString() : num.toLocaleString(undefined, { maximumFractionDigits: 2 });
  }
  return Number.isInteger(num) ? String(num) : num.toFixed(2);
}

/**
 * 纯自研中国式报表扩展与公式求值引擎：
 * 1) 横向扩展 (→) + 自动撑宽上方合并表头
 * 2) 纵向扩展 (↓) + 双向交叉过滤聚合
 * 3) 相邻同名纵向合并 (rowSpan)
 * 4) 单元格公式 (=SUM / =AVG / =MAX / =MIN / 四则运算) 与条件预警着色
 */
export function evaluateReportGrid(
  tpl: ChineseReportTemplate,
  datasetRowsMap: Record<string, any[]>
): RenderedCell[][] {
  // Step 1: 找出每个模板列是否需要横向扩展
  interface ColSlot {
    tplCol: number;
    filter?: { dsId: string; field: string; value: string };
  }
  const colSlots: ColSlot[] = [];
  const tplColToOutCols: Record<number, number[]> = {};

  for (let c = 0; c < tpl.cols; c++) {
    let rightBind: { dsId: string; field: string } | null = null;
    for (let r = 0; r < tpl.rows; r++) {
      const cell = tpl.cells[cellKey(r, c)];
      if (cell && cell.expand === 'right') {
        rightBind = parseFieldBinding(cell.value);
        if (rightBind) break;
      }
    }
    tplColToOutCols[c] = [];
    if (rightBind) {
      const rows = datasetRowsMap[rightBind.dsId] || [];
      const uniq = Array.from(new Set(rows.map((row) => String(row[rightBind!.field] ?? '')))).filter(Boolean);
      const vals = uniq.length ? uniq : ['(无数据)'];
      for (const v of vals) {
        tplColToOutCols[c].push(colSlots.length);
        colSlots.push({ tplCol: c, filter: { dsId: rightBind.dsId, field: rightBind.field, value: v } });
      }
    } else {
      tplColToOutCols[c].push(colSlots.length);
      colSlots.push({ tplCol: c });
    }
  }

  // Step 2: 找出每个模板行是否需要纵向扩展
  interface RowSlot {
    tplRow: number;
    filters?: Array<{ dsId: string; field: string; value: string }>;
  }
  const rowSlots: RowSlot[] = [];
  const tplRowToOutRows: Record<number, number[]> = {};

  for (let r = 0; r < tpl.rows; r++) {
    const downBinds: Array<{ col: number; dsId: string; field: string }> = [];
    for (let c = 0; c < tpl.cols; c++) {
      const cell = tpl.cells[cellKey(r, c)];
      if (cell && cell.expand === 'down') {
        const b = parseFieldBinding(cell.value);
        if (b) downBinds.push({ col: c, ...b });
      }
    }
    tplRowToOutRows[r] = [];
    if (downBinds.length) {
      const primaryDs = downBinds[0].dsId;
      const rows = datasetRowsMap[primaryDs] || [];
      const seen = new Set<string>();
      const combos: Array<Array<{ dsId: string; field: string; value: string }>> = [];
      for (const row of rows) {
        const key = downBinds.map((b) => String(row[b.field] ?? '')).join('|||');
        if (!seen.has(key)) {
          seen.add(key);
          combos.push(downBinds.map((b) => ({ dsId: b.dsId, field: b.field, value: String(row[b.field] ?? '') })));
        }
      }
      if (!combos.length) {
        combos.push(downBinds.map((b) => ({ dsId: b.dsId, field: b.field, value: '(无数据)' })));
      }
      for (const filters of combos) {
        tplRowToOutRows[r].push(rowSlots.length);
        rowSlots.push({ tplRow: r, filters });
      }
    } else {
      tplRowToOutRows[r].push(rowSlots.length);
      rowSlots.push({ tplRow: r });
    }
  }

  // Step 3: 构建展开后的基础矩阵并填充静态值 / 数据集聚合值
  const outRows = rowSlots.length;
  const outCols = colSlots.length;
  const grid: RenderedCell[][] = Array.from({ length: outRows }, (_, r) =>
    Array.from({ length: outCols }, (_, c) => ({
      r,
      c,
      text: '',
      rawNum: null,
      rowSpan: 1,
      colSpan: 1,
      hidden: false,
      style: { align: 'left' },
    }))
  );

  // 保存每个输出格对应的原始模板格，便于公式求值
  const formulaCells: Array<{ r: number; c: number; expr: string; tplCell: ReportCell }> = [];

  for (let or = 0; or < outRows; or++) {
    const rSlot = rowSlots[or];
    for (let oc = 0; oc < outCols; oc++) {
      const cSlot = colSlots[oc];
      const tplCell = tpl.cells[cellKey(rSlot.tplRow, cSlot.tplCol)];
      if (!tplCell) continue;

      const outCell = grid[or][oc];
      outCell.style = { ...(tplCell.style || { align: 'left' }) };

      // 处理合并单元格（支持横向扩展自动撑宽 colSpan）
      const isFirstOutRowOfTpl = tplRowToOutRows[rSlot.tplRow][0] === or;
      const isFirstOutColOfTpl = tplColToOutCols[cSlot.tplCol][0] === oc;

      if (tplCell.hidden) {
        outCell.hidden = true;
        continue;
      }

      if ((tplCell.rowSpan || 1) > 1 || (tplCell.colSpan || 1) > 1) {
        if (!isFirstOutRowOfTpl || !isFirstOutColOfTpl) {
          outCell.hidden = true;
          continue;
        }
        let spanR = 0;
        for (let dr = 0; dr < (tplCell.rowSpan || 1); dr++) {
          spanR += (tplRowToOutRows[rSlot.tplRow + dr] || [0]).length;
        }
        let spanC = 0;
        for (let dc = 0; dc < (tplCell.colSpan || 1); dc++) {
          spanC += (tplColToOutCols[cSlot.tplCol + dc] || [0]).length;
        }
        outCell.rowSpan = Math.max(1, spanR);
        outCell.colSpan = Math.max(1, spanC);
        for (let rr = or; rr < Math.min(outRows, or + outCell.rowSpan); rr++) {
          for (let cc = oc; cc < Math.min(outCols, oc + outCell.colSpan); cc++) {
            if (rr !== or || cc !== oc) grid[rr][cc].hidden = true;
          }
        }
      } else if (tplColToOutCols[cSlot.tplCol].length > 1 && tplCell.expand !== 'right' && !parseFieldBinding(tplCell.value) && !String(tplCell.value || '').startsWith('=')) {
        // 横向扩展列上方的非扩展标题单元格自动跨所有展开列合并！
        if (!isFirstOutColOfTpl) {
          outCell.hidden = true;
          continue;
        }
        outCell.colSpan = tplColToOutCols[cSlot.tplCol].length;
        for (let cc = oc + 1; cc < oc + outCell.colSpan; cc++) {
          grid[or][cc].hidden = true;
        }
      }

      const rawVal = String(tplCell.value ?? '').trim();
      if (rawVal.startsWith('=')) {
        formulaCells.push({ r: or, c: oc, expr: rawVal, tplCell });
        continue;
      }

      const binding = parseFieldBinding(rawVal);
      if (binding) {
        if (tplCell.expand === 'right' && cSlot.filter) {
          outCell.text = cSlot.filter.value;
        } else if (tplCell.expand === 'down' && rSlot.filters) {
          const matched = rSlot.filters.find((f) => f.field === binding.field);
          outCell.text = matched ? matched.value : '';
        } else {
          // 按当前行上下文 + 当前列上下文交叉过滤并聚合
          const allRows = datasetRowsMap[binding.dsId] || [];
          const filtered = allRows.filter((row) => {
            if (rSlot.filters) {
              for (const f of rSlot.filters) {
                if (f.dsId === binding.dsId && String(row[f.field] ?? '') !== f.value) return false;
              }
            }
            if (cSlot.filter && cSlot.filter.dsId === binding.dsId) {
              if (String(row[cSlot.filter.field] ?? '') !== cSlot.filter.value) return false;
            }
            return true;
          });
          const nums = filtered.map((row) => Number(row[binding.field])).filter((n) => !Number.isNaN(n));
          if (nums.length) {
            const agg = tplCell.agg || 'SUM';
            let res = 0;
            if (agg === 'SUM') res = nums.reduce((a, b) => a + b, 0);
            else if (agg === 'AVG') res = nums.reduce((a, b) => a + b, 0) / nums.length;
            else if (agg === 'COUNT') res = nums.length;
            else res = nums[0];
            outCell.rawNum = res;
            outCell.text = formatCellValue(res, outCell.style.format);
          } else if (filtered.length) {
            outCell.text = String(filtered[0][binding.field] ?? '');
          } else {
            outCell.rawNum = 0;
            outCell.text = formatCellValue(0, outCell.style.format);
          }
        }
      } else {
        const asNum = rawVal !== '' && !Number.isNaN(Number(rawVal)) ? Number(rawVal) : null;
        outCell.rawNum = asNum;
        outCell.text = asNum !== null && outCell.style.format && outCell.style.format !== 'general'
          ? formatCellValue(asNum, outCell.style.format)
          : rawVal;
      }
    }
  }

  // Step 4: 两轮公式求值（第 1 轮求 SUM/AVG/行小计，第 2 轮求依赖第 1 轮结果的比率/总计占比）
  const resolveRefNums = (refStr: string, curOr: number, curOc: number): number[] => {
    const clean = refStr.replace(/\$/g, '').trim().toUpperCase();
    const m = clean.match(/^([A-Z]+)(\d+)$/);
    if (!m) return [];
    const tplC = letterToColIndex(m[1]);
    const tplR = parseInt(m[2], 10) - 1;
    const mappedRows = tplRowToOutRows[tplR] || [];
    const mappedCols = tplColToOutCols[tplC] || [];
    const curTplR = rowSlots[curOr].tplRow;
    const curTplC = colSlots[curOc].tplCol;

    // 帆软经典定位规则：同模板行取当前展开行，同模板列取当前展开列，否则取全部展开集合
    const targetRows = tplR === curTplR ? [curOr] : mappedRows;
    const targetCols = tplC === curTplC ? [curOc] : mappedCols;

    const vals: number[] = [];
    for (const rr of targetRows) {
      for (const cc of targetCols) {
        const v = grid[rr]?.[cc]?.rawNum;
        if (v !== null && v !== undefined && Number.isFinite(v)) vals.push(v);
      }
    }
    return vals;
  };

  for (let pass = 0; pass < 2; pass++) {
    for (const fc of formulaCells) {
      const expr = fc.expr.slice(1).trim();
      let val: number | null = null;
      const fnMatch = expr.match(/^(SUM|AVG|MAX|MIN|COUNT)\(([^)]+)\)$/i);
      if (fnMatch) {
        const fn = fnMatch[1].toUpperCase();
        const arg = fnMatch[2].trim();
        const nums = resolveRefNums(arg, fc.r, fc.c);
        if (fn === 'SUM') val = nums.reduce((a, b) => a + b, 0);
        else if (fn === 'AVG') val = nums.length ? nums.reduce((a, b) => a + b, 0) / nums.length : 0;
        else if (fn === 'MAX') val = nums.length ? Math.max(...nums) : 0;
        else if (fn === 'MIN') val = nums.length ? Math.min(...nums) : 0;
        else if (fn === 'COUNT') val = nums.length;
      } else {
        // 支持简单四则运算，如 C4/E4, (C4-D4)/E4, C3/$C$4
        const replaced = expr.replace(/\$?[A-Z]+\$?\d+/gi, (tok) => {
          const nums = resolveRefNums(tok, fc.r, fc.c);
          const sum = nums.reduce((a, b) => a + b, 0);
          return String(sum);
        });
        if (/^[0-9+\-*/().\s]+$/.test(replaced)) {
          try {
            const evaluated = Function(`"use strict"; return (${replaced});`)();
            val = typeof evaluated === 'number' && Number.isFinite(evaluated) ? evaluated : 0;
          } catch {
            val = 0;
          }
        }
      }
      if (val !== null) {
        const cell = grid[fc.r][fc.c];
        cell.rawNum = val;
        cell.text = formatCellValue(val, cell.style.format);
      }
    }
  }

  // Step 5: 相邻同名纵向自动合并 (mergeSame)
  for (let oc = 0; oc < outCols; oc++) {
    const cSlot = colSlots[oc];
    let r = 0;
    while (r < outRows) {
      const tplCell = tpl.cells[cellKey(rowSlots[r].tplRow, cSlot.tplCol)];
      const cur = grid[r][oc];
      if (tplCell?.mergeSame && !cur.hidden && cur.text) {
        let span = 1;
        while (
          r + span < outRows &&
          rowSlots[r + span].tplRow === rowSlots[r].tplRow &&
          !grid[r + span][oc].hidden &&
          grid[r + span][oc].text === cur.text
        ) {
          grid[r + span][oc].hidden = true;
          span++;
        }
        cur.rowSpan = span;
        r += span;
      } else {
        r++;
      }
    }
  }

  // Step 6: 应用条件预警着色
  for (let or = 0; or < outRows; or++) {
    for (let oc = 0; oc < outCols; oc++) {
      const tplCell = tpl.cells[cellKey(rowSlots[or].tplRow, colSlots[oc].tplCol)];
      const cell = grid[or][oc];
      if (tplCell?.alert?.enabled && cell.rawNum !== null) {
        if (tplCell.alert.lowThreshold !== undefined && cell.rawNum < tplCell.alert.lowThreshold) {
          cell.alertClass = 'alert-low';
        } else if (tplCell.alert.highThreshold !== undefined && cell.rawNum >= tplCell.alert.highThreshold) {
          cell.alertClass = 'alert-high';
        }
      }
    }
  }

  return grid;
}

/**
 * 保留合并单元格（rowspan/colspan）与样式导出为标准 Excel (.xls) 文件
 */
export function exportRenderedGridToExcel(tpl: ChineseReportTemplate, grid: RenderedCell[][]) {
  const esc = (s: string) =>
    String(s ?? '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;');

  const rowsHtml = grid
    .map((row) => {
      const tds = row
        .filter((c) => !c.hidden)
        .map((c) => {
          const styles: string[] = [
            'border:1px solid #d9d9d9',
            'padding:6px 10px',
            `text-align:${c.style.align || 'left'}`,
          ];
          if (c.style.bold) styles.push('font-weight:bold');
          if (c.style.fontSize) styles.push(`font-size:${c.style.fontSize}px`);
          if (c.alertClass === 'alert-low') styles.push('background:#fff1f0;color:#cf1322');
          else if (c.alertClass === 'alert-high') styles.push('background:#f6ffed;color:#389e0d');
          else {
            if (c.style.bg) styles.push(`background:${c.style.bg}`);
            if (c.style.color) styles.push(`color:${c.style.color}`);
          }
          return `<td rowspan="${c.rowSpan}" colspan="${c.colSpan}" style="${styles.join(';')}">${esc(c.text)}</td>`;
        })
        .join('');
      return `<tr>${tds}</tr>`;
    })
    .join('');

  const html = `
    <html xmlns:o="urn:schemas-microsoft-com:office:office"
          xmlns:x="urn:schemas-microsoft-com:office:excel"
          xmlns="http://www.w3.org/TR/REC-html40">
    <head><meta charset="UTF-8" /></head>
    <body>
      <table style="border-collapse:collapse;font-family:'PingFang SC','Microsoft YaHei',sans-serif;font-size:13px">
        ${rowsHtml}
      </table>
    </body></html>`;

  const blob = new Blob(['\uFEFF' + html], { type: 'application/vnd.ms-excel;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `${tpl.name || 'chinese_report'}.xls`;
  a.click();
  URL.revokeObjectURL(url);
}
