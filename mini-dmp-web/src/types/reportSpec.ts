export type ExpandDir = 'NONE' | 'DOWN' | 'RIGHT';

export interface StyleDef {
  bold?: boolean;
  align?: 'left' | 'center' | 'right';
  bg?: string;
  color?: string;
  fontSize?: number;
  format?: 'general' | 'number' | 'currency' | 'percent';
  diagonal?: boolean;
}

export interface CellAlertInline {
  enabled?: boolean;
  lowThreshold?: number;
  highThreshold?: number;
}

export interface ParentRef {
  mode: 'AUTO' | 'NONE' | 'COORD';
  ref?: string;
}

export interface DatasetJoin {
  targetField: string;
  parentField: string;
}

export interface CellSpec {
  value: string;
  rowSpan?: number;
  colSpan?: number;
  hidden?: boolean;
  expand?: ExpandDir;
  mergeSame?: boolean;
  agg?: 'SUM' | 'AVG' | 'COUNT' | 'MAX' | 'MIN' | 'FIRST';
  leftParent?: ParentRef;
  topParent?: ParentRef;
  datasetJoin?: DatasetJoin[];
  styleId?: string;
  style?: StyleDef;
  alert?: CellAlertInline;
  widget?: Record<string, any>;
  drill?: Record<string, any>;
}

export interface ParamDef {
  name: string;
  label: string;
  dataType?: 'STRING' | 'NUMBER' | 'DATE' | 'STRING_ARRAY';
  widget?: 'INPUT' | 'SELECT' | 'MULTI_SELECT' | 'DATE_PICKER' | 'MONTH_PICKER';
  required?: boolean;
  defaultValueExpr?: string;
  staticOptions?: string[];
}

export interface FilterBinding {
  field: string;
  op?: string;
  paramRef?: string;
  staticValue?: string;
  ignoreIfEmpty?: boolean;
}

export interface DatasetDef {
  id: string;
  name: string;
  provider: 'SEMANTIC' | 'SQL';
  modelCode?: string;
  dimensions?: string[];
  metrics?: string[];
  filters?: FilterBinding[];
  dsCode?: string;
  sql?: string;
  maxRows?: number;
}

export interface SheetSpec {
  sheetId: string;
  name: string;
  rows: number;
  cols: number;
  freezeRows?: number;
  freezeCols?: number;
  colWidths?: Record<string, number>;
  cells: Record<string, CellSpec>;
}

export interface ReportSpec {
  specVersion?: string;
  meta: {
    title: string;
    orgName?: string;
    periodLabel?: string;
    description?: string;
  };
  params: ParamDef[];
  datasets: DatasetDef[];
  styles?: Record<string, StyleDef>;
  sheets: SheetSpec[];
  alerts?: any[];
  printConfig?: {
    orientation?: string;
    paperSize?: string;
    repeatHeaderRows?: number[];
    watermarkExpr?: string;
  };
}

export interface ReportSummary {
  reportId: string;
  shortCode?: string;
  name: string;
  orgName?: string;
  description?: string;
  category?: string;
  status: 'DRAFT' | 'PUBLISHED' | 'ARCHIVED';
  draftVersion: number;
  publishedVersion?: number;
  builtin?: boolean;
  owner?: string;
  updatedBy?: string;
  updatedAt?: string;
}

export interface ReportDetail extends ReportSummary {
  spec: ReportSpec;
}

export interface ReportVersionItem {
  versionNo: number;
  changeLog: string;
  publishedBy: string;
  publishedAt: string;
}

export interface EvaluatedCell {
  r: number;
  c: number;
  text: string;
  rawNum: number | null;
  rowSpan: number;
  colSpan: number;
  hidden: boolean;
  style: StyleDef;
  alertClass?: 'alert-low' | 'alert-high' | '';
  widgetData?: Record<string, any>;
}

export interface SheetTabMeta {
  index: number;
  sheetId: string;
  name: string;
}

export interface DroppedFieldPayload {
  dsId: string;
  field: string;
  label?: string;
  kind: 'dimension' | 'metric' | 'column';
}

export interface EvaluatedGridPage {
  sheetName: string;
  sheetIndex?: number;
  sheets?: SheetTabMeta[];
  pageNo: number;
  pageSize: number;
  totalRows: number;
  totalCols: number;
  totalPages: number;
  freezeRows: number;
  freezeCols: number;
  truncated: boolean;
  durationMs: number;
  traceId: string;
  resolvedParams: Record<string, any>;
  datasetStats: Record<string, { rowCount: number; truncated: boolean; elapsedMs: number }>;
  rows: EvaluatedCell[][];
}
