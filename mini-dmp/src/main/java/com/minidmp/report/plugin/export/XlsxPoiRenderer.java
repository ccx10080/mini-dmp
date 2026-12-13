package com.minidmp.report.plugin.export;

import com.minidmp.report.core.model.ReportCoreModels.EvaluatedCell;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGrid;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.core.ReportGridEvaluator;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.dsl.ReportModels.StyleDef;
import com.minidmp.report.spi.ExportRenderer;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 零外部依赖原生 Excel (.xlsx) 导出插件（基于标准 OOXML / JDK ZipOutputStream）：
 * 生成 100% 合规的原生 .xlsx（非 HTML 伪 .xls），保留合并单元格、字体加粗/字号、
 * Hex 背景色与预警色、数值/货币/百分比格式、边框、冻结窗格与智能列宽，打开无任何格式警告。
 */
@Component
public class XlsxPoiRenderer implements ExportRenderer {

    @Override
    public String format() {
        return "XLSX";
    }

    @Override
    public String contentType() {
        return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    }

    @Override
    public String fileExtension() {
        return ".xlsx";
    }

    @Override
    public void render(ReportSpec spec, EvaluatedGrid grid, ReportExecContext ctx, OutputStream out) throws Exception {
        renderWorkbook(spec, List.of(grid), ctx, out);
    }

    @Override
    public void renderWorkbook(ReportSpec spec, List<EvaluatedGrid> grids, ReportExecContext ctx, OutputStream out) throws Exception {
        List<EvaluatedGrid> safeGrids = (grids == null || grids.isEmpty()) ? List.of(new EvaluatedGrid()) : grids;
        StyleRegistry styleReg = new StyleRegistry();
        List<String> sheetNames = new ArrayList<>(safeGrids.size());
        List<String> sheetXmls = new ArrayList<>(safeGrids.size());

        for (int i = 0; i < safeGrids.size(); i++) {
            EvaluatedGrid grid = safeGrids.get(i);
            String rawName = (grid.getSheetName() == null || grid.getSheetName().isBlank())
                    ? ("Sheet" + (i + 1)) : grid.getSheetName();
            String safeName = sanitizeSheetName(rawName, sheetNames, i + 1);
            sheetNames.add(safeName);
            sheetXmls.add(buildSheetXml(grid, styleReg));
        }

        try (ZipOutputStream zos = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            writeEntry(zos, "[Content_Types].xml", contentTypesXml(safeGrids.size()));
            writeEntry(zos, "_rels/.rels", rootRelsXml());
            writeEntry(zos, "xl/workbook.xml", workbookXml(sheetNames));
            writeEntry(zos, "xl/_rels/workbook.xml.rels", workbookRelsXml(safeGrids.size()));
            writeEntry(zos, "xl/styles.xml", styleReg.buildStylesXml());
            for (int i = 0; i < sheetXmls.size(); i++) {
                writeEntry(zos, "xl/worksheets/sheet" + (i + 1) + ".xml", sheetXmls.get(i));
            }
            zos.finish();
        }
        out.flush();
    }

    private String sanitizeSheetName(String rawName, List<String> existing, int idx) {
        String safe = rawName.replaceAll("[\\\\/?*\\[\\]:]", "_").trim();
        if (safe.isEmpty()) safe = "Sheet" + idx;
        if (safe.length() > 31) safe = safe.substring(0, 31);
        String candidate = safe;
        int suffix = 2;
        while (existing.contains(candidate)) {
            String tag = "_" + (suffix++);
            candidate = (safe.length() + tag.length() > 31 ? safe.substring(0, 31 - tag.length()) : safe) + tag;
        }
        return candidate;
    }

    private String buildSheetXml(EvaluatedGrid grid, StyleRegistry styleReg) {
        List<List<EvaluatedCell>> rows = grid.getRows() == null ? List.of() : grid.getRows();
        int totalCols = Math.max(1, grid.getTotalCols());
        int[] maxCharWidths = new int[totalCols];
        List<String> mergeRefs = new ArrayList<>();

        StringBuilder sheetData = new StringBuilder();
        sheetData.append("<sheetData>");

        for (int r = 0; r < rows.size(); r++) {
            List<EvaluatedCell> rowCells = rows.get(r);
            int maxFont = 11;
            for (EvaluatedCell ec : rowCells) {
                if (ec.getStyle() != null && ec.getStyle().getFontSize() != null && ec.getStyle().getFontSize() > maxFont) {
                    maxFont = ec.getStyle().getFontSize();
                }
            }
            double rowHeight = Math.max(22.0, maxFont * 1.75);
            sheetData.append("<row r=\"").append(r + 1).append("\" ht=\"").append(String.format("%.1f", rowHeight)).append("\" customHeight=\"1\">");

            for (int c = 0; c < rowCells.size(); c++) {
                EvaluatedCell ec = rowCells.get(c);
                String cellRef = ReportGridEvaluator.colIndexToLetter(c) + (r + 1);
                StyleDef st = ec.getStyle() != null ? ec.getStyle() : new StyleDef();
                int styleIdx = styleReg.registerStyle(st, ec.getAlertClass());

                if (ec.isHidden()) {
                    sheetData.append("<c r=\"").append(cellRef).append("\" s=\"").append(styleIdx).append("\"/>");
                    continue;
                }

                if (ec.getRowSpan() > 1 || ec.getColSpan() > 1) {
                    int lastR = Math.min(rows.size() - 1, r + ec.getRowSpan() - 1);
                    int lastC = Math.min(totalCols - 1, c + ec.getColSpan() - 1);
                    if (lastR > r || lastC > c) {
                        String endRef = ReportGridEvaluator.colIndexToLetter(lastC) + (lastR + 1);
                        mergeRefs.add(cellRef + ":" + endRef);
                    }
                } else if (c < maxCharWidths.length) {
                    int w = estimateDisplayWidth(ec.getText());
                    if (w > maxCharWidths[c]) maxCharWidths[c] = w;
                }

                if (ec.getRawNum() != null && Double.isFinite(ec.getRawNum())) {
                    sheetData.append("<c r=\"").append(cellRef).append("\" s=\"").append(styleIdx)
                            .append("\"><v>").append(ec.getRawNum()).append("</v></c>");
                } else {
                    sheetData.append("<c r=\"").append(cellRef).append("\" s=\"").append(styleIdx)
                            .append("\" t=\"inlineStr\"><is><t>").append(xmlEsc(ec.getText() == null ? "" : ec.getText()))
                            .append("</t></is></c>");
                }
            }
            sheetData.append("</row>");
        }
        sheetData.append("</sheetData>");

        StringBuilder sheetXml = new StringBuilder();
        sheetXml.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
        sheetXml.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");

        // 冻结窗格
        sheetXml.append("<sheetViews><sheetView workbookViewId=\"0\">");
        if (grid.getFreezeRows() > 0 || grid.getFreezeCols() > 0) {
            int fx = Math.max(0, grid.getFreezeCols());
            int fy = Math.max(0, grid.getFreezeRows());
            String topLeft = ReportGridEvaluator.colIndexToLetter(fx) + (fy + 1);
            sheetXml.append("<pane");
            if (fx > 0) sheetXml.append(" xSplit=\"").append(fx).append("\"");
            if (fy > 0) sheetXml.append(" ySplit=\"").append(fy).append("\"");
            sheetXml.append(" topLeftCell=\"").append(topLeft).append("\" activePane=\"bottomRight\" state=\"frozen\"/>");
        }
        sheetXml.append("</sheetView></sheetViews>");

        // 智能列宽
        sheetXml.append("<cols>");
        for (int c = 0; c < totalCols; c++) {
            Integer explicitPx = grid.getColWidths() != null ? grid.getColWidths().get(String.valueOf(c)) : null;
            int charW = (explicitPx != null && explicitPx > 0)
                    ? Math.max(10, explicitPx / 7)
                    : Math.max(12, Math.min(maxCharWidths[c] + 4, 42));
            sheetXml.append("<col min=\"").append(c + 1).append("\" max=\"").append(c + 1)
                    .append("\" width=\"").append(charW).append("\" customWidth=\"1\"/>");
        }
        sheetXml.append("</cols>");

        sheetXml.append(sheetData);

        if (!mergeRefs.isEmpty()) {
            sheetXml.append("<mergeCells count=\"").append(mergeRefs.size()).append("\">");
            for (String ref : mergeRefs) {
                sheetXml.append("<mergeCell ref=\"").append(ref).append("\"/>");
            }
            sheetXml.append("</mergeCells>");
        }

        sheetXml.append("</worksheet>");
        return sheetXml.toString();
    }

    private void writeEntry(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private String contentTypesXml(int sheetCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
        sb.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">");
        sb.append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>");
        sb.append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>");
        sb.append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>");
        for (int i = 1; i <= sheetCount; i++) {
            sb.append("<Override PartName=\"/xl/worksheets/sheet").append(i)
                    .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        sb.append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>");
        sb.append("</Types>");
        return sb.toString();
    }

    private String rootRelsXml() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""";
    }

    private String workbookXml(List<String> sheetNames) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
        sb.append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" ");
        sb.append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets>");
        for (int i = 0; i < sheetNames.size(); i++) {
            sb.append("<sheet name=\"").append(xmlEsc(sheetNames.get(i)))
                    .append("\" sheetId=\"").append(i + 1)
                    .append("\" r:id=\"rId").append(i + 1).append("\"/>");
        }
        sb.append("</sheets></workbook>");
        return sb.toString();
    }

    private String workbookRelsXml(int sheetCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
        sb.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
        for (int i = 1; i <= sheetCount; i++) {
            sb.append("<Relationship Id=\"rId").append(i)
                    .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
                    .append(i).append(".xml\"/>");
        }
        sb.append("<Relationship Id=\"rId").append(sheetCount + 1)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>");
        sb.append("</Relationships>");
        return sb.toString();
    }

    private int estimateDisplayWidth(String text) {
        if (text == null || text.isEmpty()) return 0;
        int w = 0;
        for (int i = 0; i < text.length(); i++) {
            w += (text.charAt(i) > 127) ? 2 : 1;
        }
        return w;
    }

    private static String xmlEsc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private static String normalizeArgb(String hex) {
        if (hex == null || hex.isBlank()) return null;
        String clean = hex.trim();
        if (clean.startsWith("#")) clean = clean.substring(1);
        if (clean.length() != 6 || !clean.matches("[0-9a-fA-F]{6}")) return null;
        return "FF" + clean.toUpperCase();
    }

    /**
     * 轻量 OOXML 样式注册表（自动去重 fonts / fills / cellXfs）。
     */
    private static final class StyleRegistry {
        private final Map<String, Integer> fontMap = new LinkedHashMap<>();
        private final List<String> fontXmls = new ArrayList<>();
        private final Map<String, Integer> fillMap = new LinkedHashMap<>();
        private final List<String> fillXmls = new ArrayList<>();
        private final Map<String, Integer> xfMap = new LinkedHashMap<>();
        private final List<String> xfXmls = new ArrayList<>();

        StyleRegistry() {
            // 索引 0：默认字体与默认填充（Excel 规范要求前两个 fill 为 none 和 gray125）
            fontMap.put("default", 0);
            fontXmls.add("<font><sz val=\"10\"/><name val=\"Microsoft YaHei\"/></font>");
            fillMap.put("none", 0);
            fillXmls.add("<fill><patternFill patternType=\"none\"/></fill>");
            fillMap.put("gray125", 1);
            fillXmls.add("<fill><patternFill patternType=\"gray125\"/></fill>");
            xfMap.put("default", 0);
            xfXmls.add("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>");
        }

        int registerStyle(StyleDef st, String alertClass) {
            String bg = st.getBg();
            String color = st.getColor();
            if ("alert-low".equals(alertClass)) {
                bg = "#fff1f0";
                color = "#cf1322";
            } else if ("alert-high".equals(alertClass)) {
                bg = "#f6ffed";
                color = "#389e0d";
            }

            boolean bold = Boolean.TRUE.equals(st.getBold());
            int pt = st.getFontSize() != null ? Math.max(9, Math.min(st.getFontSize() - 1, 22)) : 10;
            String colorArgb = normalizeArgb(color);
            String bgArgb = normalizeArgb(bg);
            String align = st.getAlign() == null ? "left" : st.getAlign().toLowerCase();
            int numFmtId = switch (st.getFormat() == null ? "general" : st.getFormat().toLowerCase()) {
                case "percent" -> 164;
                case "currency" -> 165;
                case "number" -> 166;
                default -> 0;
            };

            String fontKey = bold + "|" + pt + "|" + (colorArgb == null ? "" : colorArgb);
            int fontId = fontMap.computeIfAbsent(fontKey, k -> {
                StringBuilder f = new StringBuilder("<font>");
                if (bold) f.append("<b/>");
                f.append("<sz val=\"").append(pt).append("\"/>");
                if (colorArgb != null) f.append("<color rgb=\"").append(colorArgb).append("\"/>");
                f.append("<name val=\"Microsoft YaHei\"/></font>");
                fontXmls.add(f.toString());
                return fontXmls.size() - 1;
            });

            int fillId = 0;
            if (bgArgb != null) {
                fillId = fillMap.computeIfAbsent(bgArgb, k -> {
                    fillXmls.add("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"" + bgArgb + "\"/></patternFill></fill>");
                    return fillXmls.size() - 1;
                });
            }

            String xfKey = numFmtId + "|" + fontId + "|" + fillId + "|" + align;
            final int finalFontId = fontId;
            final int finalFillId = fillId;
            return xfMap.computeIfAbsent(xfKey, k -> {
                String hAlign = ("center".equals(align) || "right".equals(align)) ? align : "left";
                xfXmls.add("<xf numFmtId=\"" + numFmtId + "\" fontId=\"" + finalFontId + "\" fillId=\"" + finalFillId
                        + "\" borderId=\"1\" xfId=\"0\" applyFont=\"1\" applyFill=\"" + (finalFillId > 0 ? "1" : "0")
                        + "\" applyBorder=\"1\" applyNumberFormat=\"" + (numFmtId > 0 ? "1" : "0")
                        + "\" applyAlignment=\"1\"><alignment horizontal=\"" + hAlign + "\" vertical=\"center\"/></xf>");
                return xfXmls.size() - 1;
            });
        }

        String buildStylesXml() {
            StringBuilder sb = new StringBuilder();
            sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
            sb.append("<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
            sb.append("<numFmts count=\"3\">");
            sb.append("<numFmt numFmtId=\"164\" formatCode=\"0.0%\"/>");
            sb.append("<numFmt numFmtId=\"165\" formatCode=\"&quot;¥&quot;#,##0.00\"/>");
            sb.append("<numFmt numFmtId=\"166\" formatCode=\"#,##0.##\"/>");
            sb.append("</numFmts>");
            sb.append("<fonts count=\"").append(fontXmls.size()).append("\">");
            fontXmls.forEach(sb::append);
            sb.append("</fonts>");
            sb.append("<fills count=\"").append(fillXmls.size()).append("\">");
            fillXmls.forEach(sb::append);
            sb.append("</fills>");
            sb.append("<borders count=\"2\">");
            sb.append("<border><left/><right/><top/><bottom/><diagonal/></border>");
            sb.append("<border><left style=\"thin\"><color rgb=\"FFD9D9D9\"/></left><right style=\"thin\"><color rgb=\"FFD9D9D9\"/></right><top style=\"thin\"><color rgb=\"FFD9D9D9\"/></top><bottom style=\"thin\"><color rgb=\"FFD9D9D9\"/></bottom><diagonal/></border>");
            sb.append("</borders>");
            sb.append("<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>");
            sb.append("<cellXfs count=\"").append(xfXmls.size()).append("\">");
            xfXmls.forEach(sb::append);
            sb.append("</cellXfs>");
            sb.append("</styleSheet>");
            return sb.toString();
        }
    }
}
