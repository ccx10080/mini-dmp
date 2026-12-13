package com.minidmp.report.core;

import com.minidmp.report.core.FormulaEngine.FormulaCellTask;
import com.minidmp.report.core.FormulaEngine.GridRefResolver;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedCell;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGrid;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGridPage;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.AlertCondition;
import com.minidmp.report.dsl.ReportModels.AlertRuleDef;
import com.minidmp.report.dsl.ReportModels.CellSpec;
import com.minidmp.report.dsl.ReportModels.DatasetJoin;
import com.minidmp.report.dsl.ReportModels.ParentRef;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.dsl.ReportModels.SheetSpec;
import com.minidmp.report.dsl.ReportModels.StyleDef;
import com.minidmp.report.plugin.function.FunctionRegistry;
import com.minidmp.report.spi.CellWidgetPlugin;
import com.minidmp.report.spi.DatasetProvider.DatasetResult;
import org.springframework.stereotype.Component;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 3–5：服务端中国式报表展开、显式父格树（分片/分组小计）、多数据集关联、
 * AST+Kahn 拓扑排序公式求值、相邻合并、条件预警与跨页拆补分页引擎。
 */
@Component
public class ReportGridEvaluator {

    private static final Pattern FIELD_BINDING_PATTERN = Pattern.compile("^\\$\\{([a-zA-Z0-9_]+)\\.([a-zA-Z0-9_]+)\\}$");
    private static final Pattern COORD_PATTERN = Pattern.compile("^\\$?([A-Za-z]+)\\$?(\\d+)$");

    private final ParamResolver paramResolver;
    private final FormulaEngine formulaEngine;
    private final Map<String, CellWidgetPlugin> widgetPlugins = new LinkedHashMap<>();

    public ReportGridEvaluator(ParamResolver paramResolver,
                               FormulaEngine formulaEngine,
                               List<CellWidgetPlugin> plugins) {
        this.paramResolver = paramResolver;
        this.formulaEngine = formulaEngine;
        if (plugins != null) {
            for (CellWidgetPlugin p : plugins) {
                if (p != null && p.widgetType() != null) {
                    widgetPlugins.put(p.widgetType().trim().toUpperCase(), p);
                }
            }
        }
    }

    public EvaluatedGrid evaluate(ReportSpec spec, Map<String, DatasetResult> datasetResults, ReportExecContext ctx) {
        return evaluate(spec, 0, datasetResults, ctx, Map.of());
    }

    public EvaluatedGrid evaluate(ReportSpec spec, int sheetIndex, Map<String, DatasetResult> datasetResults,
                                  ReportExecContext ctx, Map<String, EvaluatedGrid> otherSheets) {
        SheetSpec sheet;
        if (spec.getSheets() != null && !spec.getSheets().isEmpty()) {
            int safeIdx = Math.max(0, Math.min(sheetIndex, spec.getSheets().size() - 1));
            sheet = spec.getSheets().get(safeIdx);
        } else {
            sheet = new SheetSpec();
        }
        Map<String, StyleDef> stylePool = spec.getStyles() != null ? spec.getStyles() : Map.of();
        Map<String, AlertRuleDef> alertPool = new LinkedHashMap<>();
        if (spec.getAlerts() != null) {
            for (AlertRuleDef a : spec.getAlerts()) {
                if (a != null && a.getId() != null) alertPool.put(a.getId(), a);
            }
        }

        // Step 1: 计算列展开槽位 (RIGHT)
        List<ColSlot> colSlots = new ArrayList<>();
        Map<Integer, List<Integer>> tplColToOutCols = new LinkedHashMap<>();
        Set<Integer> rightExpandTplCols = new LinkedHashSet<>();

        for (int c = 0; c < sheet.getCols(); c++) {
            FieldBinding rightBind = null;
            for (int r = 0; r < sheet.getRows(); r++) {
                CellSpec cell = getCell(sheet, r, c);
                if (cell != null && "RIGHT".equalsIgnoreCase(cell.getExpand())) {
                    rightBind = parseFieldBinding(cell.getValue());
                    if (rightBind != null) break;
                }
            }
            List<Integer> outCols = new ArrayList<>();
            tplColToOutCols.put(c, outCols);
            if (rightBind != null) {
                rightExpandTplCols.add(c);
                List<Map<String, Object>> rows = rowsOf(datasetResults, rightBind.dsId);
                Set<String> uniq = new LinkedHashSet<>();
                for (Map<String, Object> row : rows) {
                    String v = stringify(row.get(rightBind.field));
                    if (!v.isEmpty()) uniq.add(v);
                }
                List<String> vals = uniq.isEmpty() ? List.of("(无数据)") : new ArrayList<>(uniq);
                for (String v : vals) {
                    outCols.add(colSlots.size());
                    colSlots.add(new ColSlot(c, new FilterKV(rightBind.dsId, rightBind.field, v)));
                }
            } else {
                outCols.add(colSlots.size());
                colSlots.add(new ColSlot(c, null));
            }
        }

        // Step 2: 识别显式父格分组小计行（行内无 DOWN 扩展，但显式声明 leftParent=COORD 指向某 DOWN 行）
        Map<Integer, List<SubtotalAttachment>> subtotalsByParentRow = new LinkedHashMap<>();
        Set<Integer> attachedSubtotalRows = new LinkedHashSet<>();
        for (int r = 0; r < sheet.getRows(); r++) {
            if (hasDownExpand(sheet, r)) continue;
            ParentCoord parentCoord = findExplicitRowLeftParent(sheet, r);
            if (parentCoord != null && parentCoord.row != r && hasDownExpand(sheet, parentCoord.row)) {
                CellSpec parentCell = getCell(sheet, parentCoord.row, parentCoord.col);
                FieldBinding parentBind = parentCell != null ? parseFieldBinding(parentCell.getValue()) : null;
                if (parentBind != null) {
                    subtotalsByParentRow
                            .computeIfAbsent(parentCoord.row, k -> new ArrayList<>())
                            .add(new SubtotalAttachment(r, parentCoord.col, parentBind));
                    attachedSubtotalRows.add(r);
                }
            }
        }

        // Step 3: 计算行展开槽位 (DOWN + 分片隔离 NONE + 分组小计跟随 COORD)
        List<RowSlot> rowSlots = new ArrayList<>();
        Map<Integer, List<Integer>> tplRowToOutRows = new LinkedHashMap<>();
        for (int r = 0; r < sheet.getRows(); r++) {
            tplRowToOutRows.put(r, new ArrayList<>());
        }

        for (int r = 0; r < sheet.getRows(); r++) {
            if (attachedSubtotalRows.contains(r)) {
                continue; // 已被父格分组展开阶段自动挂载输出
            }
            List<DownBinding> downBinds = collectDownBindings(sheet, r);
            if (!downBinds.isEmpty()) {
                String primaryDs = downBinds.get(0).binding.dsId;
                List<Map<String, Object>> rows = rowsOf(datasetResults, primaryDs);
                Set<String> seen = new LinkedHashSet<>();
                List<List<FilterKV>> combos = new ArrayList<>();
                for (Map<String, Object> row : rows) {
                    StringBuilder key = new StringBuilder();
                    List<FilterKV> combo = new ArrayList<>();
                    for (DownBinding db : downBinds) {
                        String v = stringify(row.get(db.binding.field));
                        key.append(v).append("|||");
                        combo.add(new FilterKV(db.binding.dsId, db.binding.field, v));
                    }
                    if (seen.add(key.toString())) {
                        combos.add(combo);
                    }
                }
                if (combos.isEmpty()) {
                    List<FilterKV> emptyCombo = new ArrayList<>();
                    for (DownBinding db : downBinds) {
                        emptyCombo.add(new FilterKV(db.binding.dsId, db.binding.field, "(无数据)"));
                    }
                    combos.add(emptyCombo);
                }

                List<SubtotalAttachment> subtotals = subtotalsByParentRow.get(r);
                if (subtotals != null && !subtotals.isEmpty()) {
                    // 按父格维度值分组展开，并在每组末尾插入小计行（带 scopeRows）
                    SubtotalAttachment primarySub = subtotals.get(0);
                    Map<String, List<List<FilterKV>>> grouped = new LinkedHashMap<>();
                    for (List<FilterKV> combo : combos) {
                        String groupVal = combo.stream()
                                .filter(f -> f.field.equals(primarySub.parentBinding.field))
                                .map(f -> f.value)
                                .findFirst().orElse("");
                        grouped.computeIfAbsent(groupVal, k -> new ArrayList<>()).add(combo);
                    }

                    for (Map.Entry<String, List<List<FilterKV>>> ge : grouped.entrySet()) {
                        String groupVal = ge.getKey();
                        List<Integer> groupOutRows = new ArrayList<>();
                        for (List<FilterKV> filters : ge.getValue()) {
                            int outR = rowSlots.size();
                            tplRowToOutRows.get(r).add(outR);
                            groupOutRows.add(outR);
                            rowSlots.add(new RowSlot(r, filters, null, groupVal));
                        }
                        for (SubtotalAttachment sub : subtotals) {
                            int subOutR = rowSlots.size();
                            tplRowToOutRows.get(sub.subtotalTplRow).add(subOutR);
                            FilterKV parentFilter = new FilterKV(
                                    sub.parentBinding.dsId, sub.parentBinding.field, groupVal);
                            rowSlots.add(new RowSlot(sub.subtotalTplRow, List.of(parentFilter),
                                    List.copyOf(groupOutRows), groupVal));
                        }
                    }
                } else {
                    for (List<FilterKV> filters : combos) {
                        int outR = rowSlots.size();
                        tplRowToOutRows.get(r).add(outR);
                        rowSlots.add(new RowSlot(r, filters, null, null));
                    }
                }
            } else {
                int outR = rowSlots.size();
                tplRowToOutRows.get(r).add(outR);
                rowSlots.add(new RowSlot(r, null, null, null));
            }
        }

        int outRows = rowSlots.size();
        int outCols = colSlots.size();
        if ((long) outRows * outCols > ctx.getMaxEvaluatedCells()) {
            throw new IllegalStateException("展开后单元格总数 (" + ((long) outRows * outCols)
                    + ") 超过安全上限 (" + ctx.getMaxEvaluatedCells() + ")，请缩小查询参数范围");
        }

        // Step 4: 构建基础矩阵并填充静态/数据绑定值
        List<List<EvaluatedCell>> grid = new ArrayList<>(outRows);
        for (int r = 0; r < outRows; r++) {
            List<EvaluatedCell> row = new ArrayList<>(outCols);
            for (int c = 0; c < outCols; c++) {
                row.add(new EvaluatedCell(r, c));
            }
            grid.add(row);
        }

        List<FormulaCellTask> formulaTasks = new ArrayList<>();

        for (int or = 0; or < outRows; or++) {
            RowSlot rSlot = rowSlots.get(or);
            for (int oc = 0; oc < outCols; oc++) {
                ColSlot cSlot = colSlots.get(oc);
                CellSpec tplCell = getCell(sheet, rSlot.tplRow, cSlot.tplCol);
                if (tplCell == null) continue;

                EvaluatedCell outCell = grid.get(or).get(oc);
                outCell.setStyle(resolveCellStyle(tplCell, stylePool));

                boolean isFirstOutRow = !tplRowToOutRows.get(rSlot.tplRow).isEmpty()
                        && tplRowToOutRows.get(rSlot.tplRow).get(0) == or;
                boolean isFirstOutCol = !tplColToOutCols.get(cSlot.tplCol).isEmpty()
                        && tplColToOutCols.get(cSlot.tplCol).get(0) == oc;

                if (tplCell.isHidden()) {
                    outCell.setHidden(true);
                    continue;
                }

                // 合并处理：小计行若重复出现，每行单独保留其横向 colSpan
                boolean isRepeatingSubtotalRow = rSlot.scopeRows != null;
                if (tplCell.getRowSpan() > 1 || tplCell.getColSpan() > 1) {
                    if ((!isFirstOutRow && !isRepeatingSubtotalRow) || !isFirstOutCol) {
                        outCell.setHidden(true);
                        continue;
                    }
                    int spanR = isRepeatingSubtotalRow ? 1 : 0;
                    if (!isRepeatingSubtotalRow) {
                        for (int dr = 0; dr < tplCell.getRowSpan(); dr++) {
                            List<Integer> mapped = tplRowToOutRows.get(rSlot.tplRow + dr);
                            spanR += (mapped != null && !mapped.isEmpty()) ? mapped.size() : 1;
                        }
                    }
                    int spanC = 0;
                    for (int dc = 0; dc < tplCell.getColSpan(); dc++) {
                        List<Integer> mapped = tplColToOutCols.get(cSlot.tplCol + dc);
                        spanC += (mapped != null && !mapped.isEmpty()) ? mapped.size() : 1;
                    }
                    outCell.setRowSpan(Math.max(1, spanR));
                    outCell.setColSpan(Math.max(1, spanC));
                    for (int rr = or; rr < Math.min(outRows, or + outCell.getRowSpan()); rr++) {
                        for (int cc = oc; cc < Math.min(outCols, oc + outCell.getColSpan()); cc++) {
                            if (rr != or || cc != oc) {
                                grid.get(rr).get(cc).setHidden(true);
                            }
                        }
                    }
                } else if (tplColToOutCols.get(cSlot.tplCol).size() > 1
                        && !"RIGHT".equalsIgnoreCase(tplCell.getExpand())
                        && !isExplicitNone(tplCell.getTopParent())
                        && parseFieldBinding(tplCell.getValue()) == null
                        && !String.valueOf(tplCell.getValue() == null ? "" : tplCell.getValue()).trim().startsWith("=")) {
                    if (!isFirstOutCol) {
                        outCell.setHidden(true);
                        continue;
                    }
                    int spanC = tplColToOutCols.get(cSlot.tplCol).size();
                    outCell.setColSpan(spanC);
                    for (int cc = oc + 1; cc < Math.min(outCols, oc + spanC); cc++) {
                        grid.get(or).get(cc).setHidden(true);
                    }
                }

                String rawVal = tplCell.getValue() == null ? "" : tplCell.getValue().trim();
                if (rawVal.startsWith("=")) {
                    formulaTasks.add(new FormulaCellTask(or, oc, rSlot.tplRow, cSlot.tplCol, rawVal, rSlot.scopeRows));
                    continue;
                }

                FieldBinding binding = parseFieldBinding(rawVal);
                if (binding != null) {
                    if ("RIGHT".equalsIgnoreCase(tplCell.getExpand()) && cSlot.filter != null) {
                        outCell.setText(cSlot.filter.value);
                    } else if ("DOWN".equalsIgnoreCase(tplCell.getExpand()) && rSlot.filters != null) {
                        String matched = rSlot.filters.stream()
                                .filter(f -> f.field.equals(binding.field))
                                .map(f -> f.value)
                                .findFirst().orElse("");
                        outCell.setText(matched);
                    } else {
                        evaluateDataBinding(binding, tplCell, rSlot, cSlot, datasetResults, outCell);
                    }
                } else {
                    String interpolated = paramResolver.interpolateText(rawVal, ctx.getResolvedParams());
                    if (rSlot.groupLabel != null && interpolated.contains("${parent}")) {
                        interpolated = interpolated.replace("${parent}", rSlot.groupLabel);
                    }
                    Double asNum = FunctionRegistry.tryToDouble(interpolated);
                    outCell.setRawNum(asNum);
                    if (asNum != null && outCell.getStyle().getFormat() != null
                            && !"general".equalsIgnoreCase(outCell.getStyle().getFormat())) {
                        outCell.setText(formatNumber(asNum, outCell.getStyle().getFormat()));
                    } else {
                        outCell.setText(interpolated);
                    }
                }

            }
        }

        // Step 5: M2/M4 AST + Kahn 拓扑排序公式求值（支持区间、层次坐标偏移、父格分组作用域、跨 Sheet 引用与 #CYCLE! 检测）
        GridRefResolver resolver = new DefaultGridRefResolver(
                rowSlots, colSlots, tplRowToOutRows, tplColToOutCols, rightExpandTplCols, otherSheets);
        formulaEngine.evaluateAll(formulaTasks, grid, resolver, ctx);

        // Step 6: 相邻同名纵向自动合并 (mergeSame)
        for (int oc = 0; oc < outCols; oc++) {
            int r = 0;
            while (r < outRows) {
                CellSpec tplCell = getCell(sheet, rowSlots.get(r).tplRow, colSlots.get(oc).tplCol);
                EvaluatedCell cur = grid.get(r).get(oc);
                if (tplCell != null && tplCell.isMergeSame() && !cur.isHidden() && cur.getText() != null && !cur.getText().isEmpty()) {
                    int span = 1;
                    while (r + span < outRows
                            && rowSlots.get(r + span).tplRow == rowSlots.get(r).tplRow
                            && !grid.get(r + span).get(oc).isHidden()
                            && cur.getText().equals(grid.get(r + span).get(oc).getText())) {
                        grid.get(r + span).get(oc).setHidden(true);
                        span++;
                    }
                    cur.setRowSpan(span);
                    r += span;
                } else {
                    r++;
                }
            }
        }

        // Step 7: 应用条件预警样式 + SPI 单元格富元素控件 (斜线表头 / 超链钻取 / 迷你数据条)
        for (int or = 0; or < outRows; or++) {
            for (int oc = 0; oc < outCols; oc++) {
                CellSpec tplCell = getCell(sheet, rowSlots.get(or).tplRow, colSlots.get(oc).tplCol);
                EvaluatedCell cell = grid.get(or).get(oc);
                if (tplCell == null || cell.isHidden()) continue;
                if (cell.getRawNum() != null) {
                    applyAlerts(tplCell, cell, alertPool);
                }
                enrichWidget(tplCell, cell, ctx);
            }
        }

        // 收集模板坐标 -> 展开后数值列表映射，供跨 Sheet 公式（如 =SUM(Sheet2!C3)）解析
        Map<String, List<Double>> tplCoordNums = new LinkedHashMap<>();
        for (int or = 0; or < outRows; or++) {
            int tr = rowSlots.get(or).tplRow;
            for (int oc = 0; oc < outCols; oc++) {
                int tc = colSlots.get(oc).tplCol;
                Double num = grid.get(or).get(oc).getRawNum();
                if (num != null && Double.isFinite(num)) {
                    tplCoordNums.computeIfAbsent(tr + "," + tc, k -> new ArrayList<>()).add(num);
                }
            }
        }

        EvaluatedGrid result = new EvaluatedGrid();
        result.setSheetId(sheet.getSheetId() != null && !sheet.getSheetId().isBlank()
                ? sheet.getSheetId() : ("sheet_" + (sheetIndex + 1)));
        result.setSheetName(sheet.getName() != null && !sheet.getName().isBlank()
                ? sheet.getName() : ("Sheet" + (sheetIndex + 1)));
        result.setTotalRows(outRows);
        result.setTotalCols(outCols);
        result.setFreezeRows(sheet.getFreezeRows());
        result.setFreezeCols(sheet.getFreezeCols());
        result.setColWidths(sheet.getColWidths() != null ? new LinkedHashMap<>(sheet.getColWidths()) : Map.of());
        result.setRows(grid);
        result.setTplCoordNums(tplCoordNums);

        boolean anyTruncated = false;
        Map<String, Object> dsStats = new LinkedHashMap<>();
        for (Map.Entry<String, DatasetResult> e : datasetResults.entrySet()) {
            if (e.getValue().truncated()) anyTruncated = true;
            dsStats.put(e.getKey(), Map.of(
                    "rowCount", e.getValue().rows().size(),
                    "truncated", e.getValue().truncated(),
                    "elapsedMs", e.getValue().elapsedMs()
            ));
        }
        result.setTruncated(anyTruncated);
        result.setDatasetStats(dsStats);
        return result;
    }

    /**
     * 服务端分页与跨页合并单元格自动拆补。
     */
    public EvaluatedGridPage paginate(EvaluatedGrid grid, int pageNo, int pageSize,
                                      long durationMs, ReportExecContext ctx) {
        int safePageSize = Math.min(Math.max(pageSize, 10), 500);
        int totalRows = grid.getTotalRows();
        int totalPages = Math.max(1, (int) Math.ceil((double) totalRows / safePageSize));
        int safePageNo = Math.min(Math.max(pageNo, 1), totalPages);

        int startRow = (safePageNo - 1) * safePageSize;
        int endRow = Math.min(totalRows, startRow + safePageSize);

        List<List<EvaluatedCell>> fullRows = grid.getRows();
        List<List<EvaluatedCell>> pageRows = new ArrayList<>(Math.max(0, endRow - startRow));

        for (int r = startRow; r < endRow; r++) {
            List<EvaluatedCell> srcRow = fullRows.get(r);
            List<EvaluatedCell> copiedRow = new ArrayList<>(srcRow.size());
            for (int c = 0; c < srcRow.size(); c++) {
                EvaluatedCell srcCell = srcRow.get(c);
                EvaluatedCell copy = srcCell.copyAtRow(r - startRow);
                if (!copy.isHidden() && copy.getRowSpan() > 1 && r + copy.getRowSpan() > endRow) {
                    copy.setRowSpan(endRow - r);
                }
                copiedRow.add(copy);
            }
            pageRows.add(copiedRow);
        }

        if (startRow > 0 && !pageRows.isEmpty()) {
            List<EvaluatedCell> firstPageRow = pageRows.get(0);
            for (int c = 0; c < firstPageRow.size(); c++) {
                if (firstPageRow.get(c).isHidden()) {
                    for (int prevR = startRow - 1; prevR >= 0; prevR--) {
                        EvaluatedCell owner = fullRows.get(prevR).get(c);
                        if (!owner.isHidden()) {
                            if (prevR + owner.getRowSpan() > startRow) {
                                int remainSpan = Math.min(prevR + owner.getRowSpan() - startRow, endRow - startRow);
                                EvaluatedCell revived = owner.copyAtRow(0);
                                revived.setHidden(false);
                                revived.setRowSpan(Math.max(1, remainSpan));
                                firstPageRow.set(c, revived);
                            }
                            break;
                        }
                    }
                }
            }
        }

        EvaluatedGridPage page = new EvaluatedGridPage();
        page.setSheetName(grid.getSheetName());
        page.setPageNo(safePageNo);
        page.setPageSize(safePageSize);
        page.setTotalRows(totalRows);
        page.setTotalCols(grid.getTotalCols());
        page.setTotalPages(totalPages);
        page.setFreezeRows(grid.getFreezeRows());
        page.setFreezeCols(grid.getFreezeCols());
        page.setTruncated(grid.isTruncated());
        page.setDurationMs(durationMs);
        page.setTraceId(ctx.getTraceId());
        page.setResolvedParams(ctx.getResolvedParams());
        page.setDatasetStats(grid.getDatasetStats());
        page.setRows(pageRows);
        return page;
    }

    private void evaluateDataBinding(FieldBinding binding, CellSpec tplCell, RowSlot rSlot, ColSlot cSlot,
                                     Map<String, DatasetResult> datasetResults, EvaluatedCell outCell) {
        List<Map<String, Object>> allRows = rowsOf(datasetResults, binding.dsId);
        List<Map<String, Object>> filtered = new ArrayList<>();
        boolean ignoreLeft = isExplicitNone(tplCell.getLeftParent());
        boolean ignoreTop = isExplicitNone(tplCell.getTopParent());

        for (Map<String, Object> row : allRows) {
            boolean match = true;
            if (!ignoreLeft && rSlot.filters != null) {
                for (FilterKV f : rSlot.filters) {
                    if (!matchFilterWithJoin(row, binding.dsId, f, tplCell.getDatasetJoin())) {
                        match = false;
                        break;
                    }
                }
            }
            if (match && !ignoreTop && cSlot.filter != null) {
                if (!matchFilterWithJoin(row, binding.dsId, cSlot.filter, tplCell.getDatasetJoin())) {
                    match = false;
                }
            }
            if (match) filtered.add(row);
        }

        List<Double> nums = new ArrayList<>();
        for (Map<String, Object> row : filtered) {
            Double d = FunctionRegistry.tryToDouble(row.get(binding.field));
            if (d != null) nums.add(d);
        }

        if (!nums.isEmpty()) {
            String agg = tplCell.getAgg() == null ? "SUM" : tplCell.getAgg().trim().toUpperCase();
            double res = switch (agg) {
                case "AVG" -> nums.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
                case "COUNT" -> nums.size();
                case "MAX" -> nums.stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
                case "MIN" -> nums.stream().mapToDouble(Double::doubleValue).min().orElse(0.0);
                case "FIRST" -> nums.get(0);
                default -> nums.stream().mapToDouble(Double::doubleValue).sum();
            };
            outCell.setRawNum(res);
            outCell.setText(formatNumber(res, outCell.getStyle().getFormat()));
        } else if (!filtered.isEmpty()) {
            outCell.setText(stringify(filtered.get(0).get(binding.field)));
        } else {
            outCell.setRawNum(0.0);
            outCell.setText(formatNumber(0.0, outCell.getStyle().getFormat()));
        }
    }

    private boolean matchFilterWithJoin(Map<String, Object> row, String targetDsId,
                                        FilterKV filter, List<DatasetJoin> joins) {
        if (filter.dsId.equals(targetDsId)) {
            return stringify(row.get(filter.field)).equals(filter.value);
        }
        if (joins != null) {
            for (DatasetJoin dj : joins) {
                if (filter.field.equals(dj.getParentField())) {
                    return stringify(row.get(dj.getTargetField())).equals(filter.value);
                }
            }
        }
        return true;
    }

    private boolean hasDownExpand(SheetSpec sheet, int r) {
        for (int c = 0; c < sheet.getCols(); c++) {
            CellSpec cell = getCell(sheet, r, c);
            if (cell != null && "DOWN".equalsIgnoreCase(cell.getExpand()) && parseFieldBinding(cell.getValue()) != null) {
                return true;
            }
        }
        return false;
    }

    private List<DownBinding> collectDownBindings(SheetSpec sheet, int r) {
        List<DownBinding> list = new ArrayList<>();
        for (int c = 0; c < sheet.getCols(); c++) {
            CellSpec cell = getCell(sheet, r, c);
            if (cell != null && "DOWN".equalsIgnoreCase(cell.getExpand())) {
                FieldBinding b = parseFieldBinding(cell.getValue());
                if (b != null) list.add(new DownBinding(c, b));
            }
        }
        return list;
    }

    private ParentCoord findExplicitRowLeftParent(SheetSpec sheet, int r) {
        for (int c = 0; c < sheet.getCols(); c++) {
            CellSpec cell = getCell(sheet, r, c);
            if (cell != null && cell.getLeftParent() != null
                    && "COORD".equalsIgnoreCase(cell.getLeftParent().getMode())
                    && cell.getLeftParent().getRef() != null) {
                ParentCoord pc = parseCoord(cell.getLeftParent().getRef());
                if (pc != null) return pc;
            }
        }
        return null;
    }

    private boolean isExplicitNone(ParentRef ref) {
        return ref != null && "NONE".equalsIgnoreCase(ref.getMode());
    }

    private ParentCoord parseCoord(String coord) {
        if (coord == null) return null;
        Matcher m = COORD_PATTERN.matcher(coord.trim());
        if (!m.matches()) return null;
        return new ParentCoord(Integer.parseInt(m.group(2)) - 1, letterToColIndex(m.group(1).toUpperCase()));
    }

    private void applyAlerts(CellSpec tplCell, EvaluatedCell cell, Map<String, AlertRuleDef> alertPool) {
        double val = cell.getRawNum();
        if (tplCell.getAlert() != null && tplCell.getAlert().isEnabled()) {
            if (tplCell.getAlert().getLowThreshold() != null && val < tplCell.getAlert().getLowThreshold()) {
                cell.setAlertClass("alert-low");
                return;
            }
            if (tplCell.getAlert().getHighThreshold() != null && val >= tplCell.getAlert().getHighThreshold()) {
                cell.setAlertClass("alert-high");
                return;
            }
        }
        if (tplCell.getAlertIds() != null) {
            for (String id : tplCell.getAlertIds()) {
                AlertRuleDef ruleDef = alertPool.get(id);
                if (ruleDef == null || ruleDef.getRules() == null) continue;
                for (AlertCondition cond : ruleDef.getRules()) {
                    if (cond.getThreshold() == null || cond.getOp() == null) continue;
                    boolean hit = switch (cond.getOp().toUpperCase()) {
                        case "LT" -> val < cond.getThreshold();
                        case "LTE" -> val <= cond.getThreshold();
                        case "GT" -> val > cond.getThreshold();
                        case "GTE" -> val >= cond.getThreshold();
                        case "EQ" -> Math.abs(val - cond.getThreshold()) < 1e-9;
                        default -> false;
                    };
                    if (hit) {
                        if (cond.getAlertClass() != null) cell.setAlertClass(cond.getAlertClass());
                        if (cond.getBg() != null) cell.getStyle().setBg(cond.getBg());
                        if (cond.getColor() != null) cell.getStyle().setColor(cond.getColor());
                        return;
                    }
                }
            }
        }
    }

    public List<String> listWidgetTypes() {
        return new ArrayList<>(widgetPlugins.keySet());
    }

    private void enrichWidget(CellSpec tplCell, EvaluatedCell outCell, ReportExecContext ctx) {
        String widgetType = null;
        if (tplCell.getDrill() != null && Boolean.TRUE.equals(tplCell.getDrill().get("enabled"))) {
            widgetType = "DRILL_LINK";
        } else if (tplCell.getWidget() != null && tplCell.getWidget().get("type") != null) {
            widgetType = String.valueOf(tplCell.getWidget().get("type")).trim().toUpperCase();
        } else if (Boolean.TRUE.equals(outCell.getStyle().getDiagonal())) {
            widgetType = "DIAGONAL_HEADER";
        }
        if (widgetType != null) {
            CellWidgetPlugin plugin = widgetPlugins.get(widgetType);
            if (plugin != null) {
                plugin.enrich(tplCell, outCell, ctx);
            }
        }
    }

    private StyleDef resolveCellStyle(CellSpec cell, Map<String, StyleDef> stylePool) {
        StyleDef s = new StyleDef();
        s.setAlign("left");
        if (cell.getStyleId() != null && stylePool.containsKey(cell.getStyleId())) {
            s.mergeFrom(stylePool.get(cell.getStyleId()));
        }
        if (cell.getStyle() != null) {
            s.mergeFrom(cell.getStyle());
        }
        return s;
    }

    private CellSpec getCell(SheetSpec sheet, int r, int c) {
        if (sheet.getCells() == null) return null;
        return sheet.getCells().get(r + "," + c);
    }

    private List<Map<String, Object>> rowsOf(Map<String, DatasetResult> map, String dsId) {
        if (map == null || dsId == null || !map.containsKey(dsId)) return List.of();
        return map.get(dsId).rows();
    }

    private FieldBinding parseFieldBinding(String val) {
        if (val == null) return null;
        Matcher m = FIELD_BINDING_PATTERN.matcher(val.trim());
        return m.matches() ? new FieldBinding(m.group(1), m.group(2)) : null;
    }

    private String stringify(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    public static String formatNumber(double num, String format) {
        if (!Double.isFinite(num)) return "-";
        if ("percent".equalsIgnoreCase(format)) {
            return new DecimalFormat("0.0%").format(num);
        }
        if ("currency".equalsIgnoreCase(format)) {
            return "¥" + new DecimalFormat("#,##0.00").format(num);
        }
        if ("number".equalsIgnoreCase(format)) {
            return Math.abs(num - Math.rint(num)) < 1e-9
                    ? new DecimalFormat("#,##0").format(num)
                    : new DecimalFormat("#,##0.##").format(num);
        }
        return Math.abs(num - Math.rint(num)) < 1e-9
                ? String.valueOf(Math.round(num))
                : new DecimalFormat("0.##").format(num);
    }

    public static int letterToColIndex(String letters) {
        int n = 0;
        for (int i = 0; i < letters.length(); i++) {
            n = n * 26 + (letters.charAt(i) - 'A' + 1);
        }
        return n - 1;
    }

    public static String colIndexToLetter(int c) {
        StringBuilder sb = new StringBuilder();
        int n = c;
        while (n >= 0) {
            sb.insert(0, (char) ('A' + (n % 26)));
            n = (n / 26) - 1;
        }
        return sb.toString();
    }

    /**
     * 展开网格引用解析器：负责将普通引用、区间引用与层次坐标偏移映射到实例网格坐标。
     */
    private static final class DefaultGridRefResolver implements GridRefResolver {
        private final List<RowSlot> rowSlots;
        private final List<ColSlot> colSlots;
        private final Map<Integer, List<Integer>> tplRowToOutRows;
        private final Map<Integer, List<Integer>> tplColToOutCols;
        private final Set<Integer> rightExpandTplCols;
        private final Map<String, EvaluatedGrid> otherSheets;

        DefaultGridRefResolver(List<RowSlot> rowSlots,
                               List<ColSlot> colSlots,
                               Map<Integer, List<Integer>> tplRowToOutRows,
                               Map<Integer, List<Integer>> tplColToOutCols,
                               Set<Integer> rightExpandTplCols,
                               Map<String, EvaluatedGrid> otherSheets) {
            this.rowSlots = rowSlots;
            this.colSlots = colSlots;
            this.tplRowToOutRows = tplRowToOutRows;
            this.tplColToOutCols = tplColToOutCols;
            this.rightExpandTplCols = rightExpandTplCols;
            this.otherSheets = otherSheets != null ? otherSheets : Map.of();
        }

        @Override
        public List<Double> resolveCrossSheet(String sheetName, String colLetters, int row1Based) {
            if (sheetName == null || sheetName.isBlank() || otherSheets.isEmpty()) return List.of();
            String target = sheetName.trim();
            EvaluatedGrid matched = null;
            for (EvaluatedGrid g : otherSheets.values()) {
                if (g == null) continue;
                if (target.equalsIgnoreCase(g.getSheetName()) || target.equalsIgnoreCase(g.getSheetId())) {
                    matched = g;
                    break;
                }
            }
            // 支持按默认编号引用，例如 Sheet2 -> idx_1
            if (matched == null && target.toUpperCase().startsWith("SHEET")) {
                try {
                    int idx = Integer.parseInt(target.substring(5).trim()) - 1;
                    matched = otherSheets.get("idx_" + idx);
                } catch (NumberFormatException ignored) {
                }
            }
            if (matched == null) return List.of();
            int tplR = row1Based - 1;
            int tplC = letterToColIndex(colLetters.toUpperCase());
            if (matched.getTplCoordNums() != null) {
                List<Double> nums = matched.getTplCoordNums().get(tplR + "," + tplC);
                if (nums != null && !nums.isEmpty()) {
                    return nums;
                }
            }
            // 回退：直接读取实例坐标
            if (matched.getRows() != null && tplR >= 0 && tplR < matched.getRows().size()) {
                List<EvaluatedCell> row = matched.getRows().get(tplR);
                if (tplC >= 0 && tplC < row.size()) {
                    Double v = row.get(tplC).getRawNum();
                    if (v != null && Double.isFinite(v)) return List.of(v);
                }
            }
            return List.of();
        }

        @Override
        public List<int[]> resolveCell(String colLetters, int row1Based, FormulaCellTask current) {
            int tplC = letterToColIndex(colLetters.toUpperCase());
            int tplR = row1Based - 1;

            List<Integer> mappedRows = tplRowToOutRows.getOrDefault(tplR, List.of());
            List<Integer> mappedCols = tplColToOutCols.getOrDefault(tplC, List.of());

            List<Integer> targetRows;
            if (tplR == current.tplRow()) {
                targetRows = List.of(current.outRow());
            } else if (current.scopeRows() != null && !current.scopeRows().isEmpty()) {
                // 分组小计行：若目标模板行位于当前分组作用域内，则只聚合当前分组的明细行
                List<Integer> scoped = new ArrayList<>();
                for (int r : current.scopeRows()) {
                    if (rowSlots.get(r).tplRow == tplR) {
                        scoped.add(r);
                    }
                }
                targetRows = scoped.isEmpty() ? mappedRows : scoped;
            } else {
                targetRows = mappedRows;
            }

            List<Integer> targetCols = (tplC == current.tplCol()) ? List.of(current.outCol()) : mappedCols;

            List<int[]> out = new ArrayList<>();
            for (int r : targetRows) {
                for (int c : targetCols) {
                    out.add(new int[]{r, c});
                }
            }
            return out;
        }

        @Override
        public List<int[]> resolveRange(String c1, int r1, String c2, int r2, FormulaCellTask current) {
            int col1 = letterToColIndex(c1.toUpperCase());
            int col2 = letterToColIndex(c2.toUpperCase());
            int minR = Math.min(r1, r2), maxR = Math.max(r1, r2);
            int minC = Math.min(col1, col2), maxC = Math.max(col1, col2);
            Set<String> seen = new LinkedHashSet<>();
            List<int[]> out = new ArrayList<>();
            for (int r = minR; r <= maxR; r++) {
                for (int c = minC; c <= maxC; c++) {
                    for (int[] rc : resolveCell(colIndexToLetter(c), r, current)) {
                        if (seen.add(rc[0] + "," + rc[1])) {
                            out.add(rc);
                        }
                    }
                }
            }
            return out;
        }

        @Override
        public List<int[]> resolveHierarchyOffset(String targetCol, int targetRow1Based,
                                                  String anchorCol, Integer anchorRow1Based,
                                                  int offset, FormulaCellTask current) {
            int targetTplC = letterToColIndex(targetCol.toUpperCase());
            int targetTplR = targetRow1Based - 1;

            // 判断是横向偏移（anchor 位于 RIGHT 扩展列）还是纵向偏移（默认）
            boolean isHorizontalAnchor = anchorCol != null
                    && rightExpandTplCols.contains(letterToColIndex(anchorCol.toUpperCase()));

            if (isHorizontalAnchor) {
                List<Integer> outCols = tplColToOutCols.getOrDefault(targetTplC, List.of());
                int curIdx = outCols.indexOf(current.outCol());
                if (curIdx < 0) return List.of();
                int targetIdx = curIdx + offset;
                if (targetIdx < 0 || targetIdx >= outCols.size()) return List.of();
                int targetOutC = outCols.get(targetIdx);
                int targetOutR = (targetTplR == current.tplRow()) ? current.outRow()
                        : tplRowToOutRows.getOrDefault(targetTplR, List.of()).stream().findFirst().orElse(-1);
                return targetOutR >= 0 ? List.of(new int[]{targetOutR, targetOutC}) : List.of();
            } else {
                List<Integer> outRows = tplRowToOutRows.getOrDefault(targetTplR, List.of());
                int curIdx = outRows.indexOf(current.outRow());
                if (curIdx < 0) return List.of();
                int targetIdx = curIdx + offset;
                if (targetIdx < 0 || targetIdx >= outRows.size()) return List.of();
                int targetOutR = outRows.get(targetIdx);
                List<Integer> targetCols = (targetTplC == current.tplCol())
                        ? List.of(current.outCol())
                        : tplColToOutCols.getOrDefault(targetTplC, List.of());
                List<int[]> out = new ArrayList<>();
                for (int tc : targetCols) {
                    out.add(new int[]{targetOutR, tc});
                }
                return out;
            }
        }
    }

    private record FieldBinding(String dsId, String field) {}
    private record DownBinding(int tplCol, FieldBinding binding) {}
    private record FilterKV(String dsId, String field, String value) {}
    private record ColSlot(int tplCol, FilterKV filter) {}
    private record RowSlot(int tplRow, List<FilterKV> filters, List<Integer> scopeRows, String groupLabel) {}
    private record ParentCoord(int row, int col) {}
    private record SubtotalAttachment(int subtotalTplRow, int parentCol, FieldBinding parentBinding) {}
}
