package com.minidmp.report.plugin.export;

import com.minidmp.report.core.ParamResolver;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedCell;
import com.minidmp.report.core.model.ReportCoreModels.EvaluatedGrid;
import com.minidmp.report.core.model.ReportCoreModels.ReportExecContext;
import com.minidmp.report.dsl.ReportModels.PrintConfigDef;
import com.minidmp.report.dsl.ReportModels.ReportSpec;
import com.minidmp.report.dsl.ReportModels.StyleDef;
import com.minidmp.report.spi.ExportRenderer;
import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.util.Matrix;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.awt.Color;
import java.io.File;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * M3/M4/M5 SPI 插件：基于 Apache PDFBox 的企业级分页中文 PDF 渲染器。
 * 支持特性：
 * - 自动加载并子集嵌入系统 TrueType/TTC 中文字体，解决中文乱码/消失与字距错乱
 * - 精确字符宽度度量 + 单元格矩形裁剪（clip），绝不发生文本越界或遮挡
 * - 多 Sheet 工作簿逐表分页导出（renderWorkbook）
 * - A4 横向/纵向页面、自动分页 + 跨页重复打印表头
 * - 跨行/跨列合并单元格、斜线表头、背景色、条件预警色、粗体与对齐
 * - 半透明动态防泄密斜向水印、页眉与页脚页码
 */
@Component
public class PdfRenderer implements ExportRenderer {

    private static final Logger log = LoggerFactory.getLogger(PdfRenderer.class);

    private static final String[] CJK_FONT_CANDIDATES = {
            "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
            "/System/Library/Fonts/STHeiti Medium.ttc",
            "/System/Library/Fonts/STHeiti Light.ttc",
            "/System/Library/Fonts/Hiragino Sans GB.ttc",
            "/System/Library/Fonts/Supplemental/Songti.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
            "C:\\Windows\\Fonts\\msyh.ttc",
            "C:\\Windows\\Fonts\\simhei.ttf"
    };

    private final ParamResolver paramResolver;

    public PdfRenderer(ParamResolver paramResolver) {
        this.paramResolver = paramResolver;
    }

    @Override
    public String format() {
        return "PDF";
    }

    @Override
    public String contentType() {
        return "application/pdf";
    }

    @Override
    public String fileExtension() {
        return ".pdf";
    }

    @Override
    public void render(ReportSpec spec, EvaluatedGrid grid, ReportExecContext ctx, OutputStream out) throws Exception {
        renderWorkbook(spec, List.of(grid), ctx, out);
    }

    @Override
    public void renderWorkbook(ReportSpec spec, List<EvaluatedGrid> grids, ReportExecContext ctx, OutputStream out) throws Exception {
        PrintConfigDef printCfg = spec.getPrintConfig() != null ? spec.getPrintConfig() : new PrintConfigDef();
        boolean landscape = !"PORTRAIT".equalsIgnoreCase(printCfg.getOrientation());
        PDRectangle pageRect = landscape
                ? new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth())
                : PDRectangle.A4;
        float pageW = pageRect.getWidth();
        float pageH = pageRect.getHeight();
        float marginX = 32f;
        float marginTop = 44f;
        float marginBottom = 34f;
        float usableW = pageW - marginX * 2f;
        float usableH = pageH - marginTop - marginBottom;

        String docTitle = (spec.getMeta() != null && spec.getMeta().getTitle() != null && !spec.getMeta().getTitle().isBlank())
                ? spec.getMeta().getTitle() : "mini-dmp 报表";
        String watermark = "";
        if (printCfg.getWatermarkExpr() != null && !printCfg.getWatermarkExpr().isBlank()) {
            watermark = paramResolver.interpolateText(printCfg.getWatermarkExpr(), ctx.getResolvedParams());
        }

        List<EvaluatedGrid> safeGrids = (grids == null || grids.isEmpty()) ? List.of(new EvaluatedGrid()) : grids;

        // 预先为每个 Sheet 划分分页任务，便于统计全局总页数
        record SheetPageTask(EvaluatedGrid grid, List<Integer> rowIndices, float[] colW, float rowH) {}
        List<SheetPageTask> allPageTasks = new ArrayList<>();

        for (EvaluatedGrid grid : safeGrids) {
            int totalRows = grid.getTotalRows();
            int totalCols = Math.max(1, grid.getTotalCols());
            float[] colW = computeColWidths(grid, totalCols, usableW);

            List<Integer> repeatHeaderRows = resolveRepeatHeaderRows(printCfg, grid, totalRows);
            float rowH = 22f;
            float headerH = repeatHeaderRows.size() * rowH;
            int bodyRowsPerPage = Math.max(1, (int) Math.floor((usableH - headerH - 8f) / rowH));

            int bodyStartRow = repeatHeaderRows.isEmpty() ? 0 : (repeatHeaderRows.get(repeatHeaderRows.size() - 1) + 1);
            if (bodyStartRow >= totalRows) {
                List<Integer> single = new ArrayList<>();
                for (int r = 0; r < totalRows; r++) single.add(r);
                allPageTasks.add(new SheetPageTask(grid, single, colW, rowH));
            } else {
                for (int r = bodyStartRow; r < totalRows; r += bodyRowsPerPage) {
                    List<Integer> pageRows = new ArrayList<>(repeatHeaderRows);
                    int end = Math.min(totalRows, r + bodyRowsPerPage);
                    for (int k = r; k < end; k++) pageRows.add(k);
                    allPageTasks.add(new SheetPageTask(grid, pageRows, colW, rowH));
                }
            }
        }
        if (allPageTasks.isEmpty()) {
            allPageTasks.add(new SheetPageTask(safeGrids.get(0), List.of(), new float[]{usableW}, 22f));
        }

        try (PDDocument doc = new PDDocument()) {
            List<TrueTypeCollection> openCollections = new ArrayList<>();
            try {
                PDFont font = loadCjkFont(doc, openCollections);
                int totalPages = allPageTasks.size();

                for (int p = 0; p < totalPages; p++) {
                    SheetPageTask task = allPageTasks.get(p);
                    EvaluatedGrid grid = task.grid();
                    PDPage page = new PDPage(pageRect);
                    doc.addPage(page);

                    try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                        // 1. 页眉
                        String headerText = safeGrids.size() > 1 && grid.getSheetName() != null
                                ? (docTitle + " · " + grid.getSheetName()) : docTitle;
                        drawSingleLineText(cs, font, 10.5f, new Color(78, 89, 105),
                                safeText(font, headerText), marginX, pageH - 26f);

                        // 2. 表格正文
                        List<List<EvaluatedCell>> rows = grid.getRows();
                        List<Integer> rowIndices = task.rowIndices();
                        float[] colW = task.colW();
                        int totalCols = colW.length;
                        float rowH = task.rowH();
                        float curY = pageH - marginTop;

                        for (int localR = 0; localR < rowIndices.size(); localR++) {
                            int srcR = rowIndices.get(localR);
                            if (srcR < 0 || srcR >= rows.size()) continue;
                            List<EvaluatedCell> rowCells = rows.get(srcR);
                            float curX = marginX;

                            for (int c = 0; c < totalCols && c < rowCells.size(); c++) {
                                EvaluatedCell cell = rowCells.get(c);
                                float cw = colW[c];
                                if (cell.isHidden()) {
                                    curX += cw;
                                    continue;
                                }

                                int colSpan = Math.max(1, Math.min(cell.getColSpan(), totalCols - c));
                                int rowSpan = Math.max(1, Math.min(cell.getRowSpan(), rowIndices.size() - localR));
                                float spanW = 0f;
                                for (int dc = 0; dc < colSpan; dc++) spanW += colW[c + dc];
                                float spanH = rowH * rowSpan;
                                float cellBottomY = curY - spanH;

                                // 2.1 背景色
                                String bgHex = resolveBgHex(cell);
                                if (bgHex != null) {
                                    cs.setNonStrokingColor(parseColor(bgHex, Color.WHITE));
                                    cs.addRect(curX, cellBottomY, spanW, spanH);
                                    cs.fill();
                                }

                                // 2.2 边框
                                cs.setStrokingColor(new Color(209, 213, 219));
                                cs.setLineWidth(0.5f);
                                cs.addRect(curX, cellBottomY, spanW, spanH);
                                cs.stroke();

                                // 2.3 单元格内容（带严格矩形裁剪）
                                boolean isDiagonal = cell.getStyle() != null && Boolean.TRUE.equals(cell.getStyle().getDiagonal());
                                String rawText = cell.getText() == null ? "" : cell.getText();
                                Color fgColor = parseColor(resolveFgHex(cell), new Color(29, 33, 41));
                                float fontSize = (cell.getStyle() != null && cell.getStyle().getFontSize() != null)
                                        ? Math.min(13f, Math.max(8f, cell.getStyle().getFontSize().floatValue() * 0.72f))
                                        : 8.8f;
                                boolean bold = cell.getStyle() != null && Boolean.TRUE.equals(cell.getStyle().getBold());

                                cs.saveGraphicsState();
                                cs.addRect(curX + 0.8f, cellBottomY + 0.8f, Math.max(1f, spanW - 1.6f), Math.max(1f, spanH - 1.6f));
                                cs.clip();

                                if (isDiagonal) {
                                    cs.setStrokingColor(new Color(180, 186, 196));
                                    cs.setLineWidth(0.5f);
                                    cs.moveTo(curX, cellBottomY + spanH);
                                    cs.lineTo(curX + spanW, cellBottomY);
                                    cs.stroke();

                                    String[] parts = rawText.split("\\\\", 2);
                                    String bottomLeft = safeText(font, parts.length > 0 ? parts[0].trim() : "");
                                    String topRight = safeText(font, parts.length > 1 ? parts[1].trim() : "");
                                    float diagFs = Math.min(8f, fontSize);
                                    if (!topRight.isEmpty()) {
                                        float trW = measureText(font, topRight, diagFs);
                                        drawStyledText(cs, font, diagFs, fgColor, bold, topRight,
                                                Math.max(curX + 3f, curX + spanW - trW - 4f), cellBottomY + spanH - diagFs - 2f);
                                    }
                                    if (!bottomLeft.isEmpty()) {
                                        drawStyledText(cs, font, diagFs, fgColor, bold, bottomLeft,
                                                curX + 4f, cellBottomY + 3f);
                                    }
                                } else if (!rawText.isEmpty()) {
                                    String text = safeText(font, rawText);
                                    String clipped = clipText(font, text, spanW - 8f, fontSize);
                                    float textW = measureText(font, clipped, fontSize);
                                    String align = (cell.getStyle() != null && cell.getStyle().getAlign() != null)
                                            ? cell.getStyle().getAlign().toLowerCase(Locale.ROOT) : "left";
                                    float textX = switch (align) {
                                        case "right" -> Math.max(curX + 4f, curX + spanW - textW - 4f);
                                        case "center" -> curX + Math.max(4f, (spanW - textW) / 2f);
                                        default -> curX + 4f;
                                    };
                                    float textY = cellBottomY + (spanH - fontSize) / 2f + 1.8f;
                                    drawStyledText(cs, font, fontSize, fgColor, bold, clipped, textX, textY);
                                }

                                cs.restoreGraphicsState();
                                curX += cw;
                            }
                            curY -= rowH;
                        }

                        // 3. 半透明防泄密斜向水印
                        if (!watermark.isEmpty()) {
                            String wmText = safeText(font, watermark);
                            cs.saveGraphicsState();
                            PDExtendedGraphicsState gs = new PDExtendedGraphicsState();
                            gs.setNonStrokingAlphaConstant(0.11f);
                            cs.setGraphicsStateParameters(gs);
                            cs.setNonStrokingColor(new Color(22, 93, 255));
                            double rad = Math.toRadians(24);
                            float[] wxList = {pageW * 0.14f, pageW * 0.54f};
                            float[] wyList = {pageH * 0.25f, pageH * 0.62f};
                            for (float wx : wxList) {
                                for (float wy : wyList) {
                                    cs.beginText();
                                    cs.setFont(font, 17f);
                                    cs.setTextMatrix(Matrix.getRotateInstance(rad, wx, wy));
                                    cs.showText(wmText);
                                    cs.endText();
                                }
                            }
                            cs.restoreGraphicsState();
                        }

                        // 4. 页脚
                        String footer = "mini-dmp 报表引擎 · Trace: "
                                + (ctx.getTraceId() == null ? "-" : ctx.getTraceId())
                                + "   |   第 " + (p + 1) + " / " + totalPages + " 页";
                        drawSingleLineText(cs, font, 8.2f, new Color(115, 122, 134),
                                safeText(font, footer), marginX, 16f);
                    }
                }

                doc.save(out);
                out.flush();
            } finally {
                for (TrueTypeCollection ttc : openCollections) {
                    try {
                        ttc.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    private PDFont loadCjkFont(PDDocument doc, List<TrueTypeCollection> openCollections) {
        for (String path : CJK_FONT_CANDIDATES) {
            File f = new File(path);
            if (!f.exists() || !f.isFile()) continue;
            try {
                if (path.toLowerCase(Locale.ROOT).endsWith(".ttc")) {
                    TrueTypeCollection ttc = new TrueTypeCollection(f);
                    openCollections.add(ttc);
                    TrueTypeFont[] holder = new TrueTypeFont[1];
                    ttc.processAllFonts(ttf -> {
                        if (holder[0] == null) holder[0] = ttf;
                    });
                    if (holder[0] != null) {
                        return PDType0Font.load(doc, holder[0], true);
                    }
                } else {
                    return PDType0Font.load(doc, f);
                }
            } catch (Exception e) {
                log.debug("Failed loading CJK font {}: {}", path, e.getMessage());
            }
        }
        log.warn("No system CJK TrueType font found; falling back to Helvetica (non-ASCII characters will be replaced)");
        return PDType1Font.HELVETICA;
    }

    private float[] computeColWidths(EvaluatedGrid grid, int totalCols, float usableW) {
        float[] colW = new float[totalCols];
        float rawTotal = 0f;
        for (int c = 0; c < totalCols; c++) {
            Integer px = grid.getColWidths() != null ? grid.getColWidths().get(String.valueOf(c)) : null;
            colW[c] = (px != null && px > 30) ? px.floatValue() : 110f;
            rawTotal += colW[c];
        }
        float scale = usableW / Math.max(1f, rawTotal);
        for (int c = 0; c < totalCols; c++) {
            colW[c] *= scale;
        }
        return colW;
    }

    private List<Integer> resolveRepeatHeaderRows(PrintConfigDef printCfg, EvaluatedGrid grid, int totalRows) {
        List<Integer> repeatHeaderRows = new ArrayList<>();
        if (printCfg.getRepeatHeaderRows() != null && !printCfg.getRepeatHeaderRows().isEmpty()) {
            for (Integer rIdx : printCfg.getRepeatHeaderRows()) {
                if (rIdx != null && rIdx >= 0 && rIdx < totalRows) repeatHeaderRows.add(rIdx);
            }
        } else if (grid.getFreezeRows() > 0) {
            int maxFreeze = Math.min(grid.getFreezeRows(), Math.min(totalRows, 4));
            for (int r = 0; r < maxFreeze; r++) repeatHeaderRows.add(r);
        }
        return repeatHeaderRows;
    }

    private void drawSingleLineText(PDPageContentStream cs, PDFont font, float fontSize, Color color,
                                    String text, float x, float y) throws Exception {
        if (text == null || text.isEmpty()) return;
        cs.setNonStrokingColor(color);
        cs.beginText();
        cs.setFont(font, fontSize);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
    }

    private void drawStyledText(PDPageContentStream cs, PDFont font, float fontSize, Color color, boolean bold,
                                String text, float x, float y) throws Exception {
        if (text == null || text.isEmpty()) return;
        cs.setNonStrokingColor(color);
        cs.beginText();
        cs.setFont(font, fontSize);
        cs.newLineAtOffset(x, y);
        cs.showText(text);
        cs.endText();
        if (bold) {
            // 对无独立 Bold 字重的 CJK 字体采用 0.28pt 水平微偏移实现清晰加粗
            cs.beginText();
            cs.setFont(font, fontSize);
            cs.newLineAtOffset(x + 0.28f, y);
            cs.showText(text);
            cs.endText();
        }
    }

    private float measureText(PDFont font, String text, float fontSize) {
        if (text == null || text.isEmpty()) return 0f;
        try {
            return font.getStringWidth(text) / 1000f * fontSize;
        } catch (Exception e) {
            return text.length() * fontSize * 0.6f;
        }
    }

    private String clipText(PDFont font, String text, float maxW, float fontSize) {
        if (text == null || text.isEmpty() || maxW <= fontSize) return "";
        if (measureText(font, text, fontSize) <= maxW) return text;
        String ellipsis = safeText(font, "…");
        float ellW = measureText(font, ellipsis, fontSize);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            String candidate = sb.toString() + ch;
            if (measureText(font, candidate, fontSize) + ellW > maxW) {
                break;
            }
            sb.append(ch);
        }
        return sb.append(ellipsis).toString();
    }

    /**
     * 过滤掉换行符与当前字体无法编码的生僻控制字符，防止 PDFBox 抛出编码异常。
     */
    private String safeText(PDFont font, String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        StringBuilder sb = new StringBuilder(cleaned.length());
        for (int i = 0; i < cleaned.length(); ) {
            int cp = cleaned.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isISOControl(cp)) continue;
            String ch = new String(Character.toChars(cp));
            try {
                font.encode(ch);
                sb.append(ch);
            } catch (Exception ignored) {
                if (cp > 127) {
                    sb.append('?');
                }
            }
        }
        return sb.toString();
    }

    private String resolveBgHex(EvaluatedCell cell) {
        if ("alert-low".equals(cell.getAlertClass())) return "#fff1f0";
        if ("alert-high".equals(cell.getAlertClass())) return "#f6ffed";
        StyleDef st = cell.getStyle();
        return (st != null && st.getBg() != null && st.getBg().startsWith("#")) ? st.getBg() : null;
    }

    private String resolveFgHex(EvaluatedCell cell) {
        if ("alert-low".equals(cell.getAlertClass())) return "#cf1322";
        if ("alert-high".equals(cell.getAlertClass())) return "#389e0d";
        StyleDef st = cell.getStyle();
        return (st != null && st.getColor() != null && st.getColor().startsWith("#")) ? st.getColor() : "#1d2129";
    }

    private Color parseColor(String hex, Color fallback) {
        if (hex == null) return fallback;
        String h = hex.replace("#", "").trim();
        if (h.length() != 6) return fallback;
        try {
            return new Color(
                    Integer.parseInt(h.substring(0, 2), 16),
                    Integer.parseInt(h.substring(2, 4), 16),
                    Integer.parseInt(h.substring(4, 6), 16)
            );
        } catch (Exception e) {
            return fallback;
        }
    }
}
