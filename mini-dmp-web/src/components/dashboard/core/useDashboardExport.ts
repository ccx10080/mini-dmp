import type { DashboardTheme } from './types';

export interface DashboardExportOptions {
  title: string;
  subtitle?: string;
  theme: DashboardTheme;
  filterSummary?: string;
}

function collectDocumentCss(): string {
  const chunks: string[] = [];
  for (const sheet of Array.from(document.styleSheets)) {
    try {
      const rules = sheet.cssRules;
      if (!rules) continue;
      for (const rule of Array.from(rules)) {
        chunks.push(rule.cssText);
      }
    } catch {
      // 忽略跨域只读样式表
    }
  }
  return chunks.join('\n');
}

function cloneWithCanvasSnapshots(sourceEl: HTMLElement): HTMLElement {
  const clone = sourceEl.cloneNode(true) as HTMLElement;
  const origCanvases = Array.from(sourceEl.querySelectorAll('canvas'));
  const clonedCanvases = Array.from(clone.querySelectorAll('canvas'));

  origCanvases.forEach((origCanvas, idx) => {
    const target = clonedCanvases[idx];
    if (!target) return;
    try {
      const dataUrl = origCanvas.toDataURL('image/png');
      const img = document.createElement('img');
      img.src = dataUrl;
      const rect = origCanvas.getBoundingClientRect();
      img.style.width = `${rect.width || origCanvas.clientWidth || origCanvas.width}px`;
      img.style.height = `${rect.height || origCanvas.clientHeight || origCanvas.height}px`;
      img.style.display = 'block';
      target.parentNode?.replaceChild(img, target);
    } catch {
      // 忽略无法导出的画布
    }
  });

  // 移除拖拽手柄与仅编辑态提示
  clone.querySelectorAll('.resize-handle, .drag-grip, .dash-palette').forEach((n) => n.remove());
  return clone;
}

function getThemeBg(theme: DashboardTheme): string {
  if (theme === 'dark-screen') return '#070c18';
  if (theme === 'minimal') return '#ffffff';
  return '#f2f3f5';
}

function escapeHtml(s: string): string {
  return String(s || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function formatExportTimestamp(): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function buildExportHeaderHtml(opts: DashboardExportOptions): string {
  const isDark = opts.theme === 'dark-screen';
  const titleColor = isDark ? '#f8fafc' : '#1d2129';
  const subColor = isDark ? '#94a3b8' : '#4e5969';
  const borderColor = isDark ? 'rgba(56, 189, 248, 0.25)' : '#e5e6eb';
  const subParts = [opts.subtitle, opts.filterSummary, `导出时间：${formatExportTimestamp()}`].filter(Boolean);

  return `
    <div style="display:flex;align-items:baseline;justify-content:space-between;flex-wrap:wrap;gap:8px;padding:0 0 12px 0;margin-bottom:14px;border-bottom:1px solid ${borderColor};">
      <div style="font-size:20px;font-weight:700;color:${titleColor};letter-spacing:-0.01em;">${escapeHtml(opts.title)}</div>
      <div style="font-size:12px;color:${subColor};">${escapeHtml(subParts.join(' · '))}</div>
    </div>
  `;
}

/**
 * 纯前端离线整板导出高清 PNG 长图（2x HiDPI），
 * 自动将 ECharts Canvas 快照为高清位图并通过 SVG foreignObject 合成下载。
 */
export async function exportDashboardAsPng(
  sourceEl: HTMLElement,
  opts: DashboardExportOptions
): Promise<void> {
  const rect = sourceEl.getBoundingClientRect();
  const padding = 24;
  const headerHeight = 52;
  const contentWidth = Math.max(Math.ceil(rect.width), 960);
  const contentHeight = Math.max(Math.ceil(sourceEl.scrollHeight || rect.height), 480);
  const totalWidth = contentWidth + padding * 2;
  const totalHeight = contentHeight + headerHeight + padding * 2;

  const css = collectDocumentCss();
  const cloned = cloneWithCanvasSnapshots(sourceEl);
  const bg = getThemeBg(opts.theme);

  const wrapperHtml = `
    <div xmlns="http://www.w3.org/1999/xhtml" class="dashboard-workspace theme-${opts.theme}" style="width:${totalWidth}px;min-height:${totalHeight}px;padding:${padding}px;box-sizing:border-box;background:${bg};font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;">
      ${buildExportHeaderHtml(opts)}
      <div style="width:${contentWidth}px;">
        ${cloned.outerHTML}
      </div>
    </div>
  `;

  const svgMarkup = `
    <svg xmlns="http://www.w3.org/2000/svg" width="${totalWidth}" height="${totalHeight}">
      <defs>
        <style type="text/css"><![CDATA[
          ${css.replace(/\]\]>/g, ']]&gt;')}
        ]]></style>
      </defs>
      <foreignObject x="0" y="0" width="100%" height="100%">
        ${wrapperHtml}
      </foreignObject>
    </svg>
  `;

  const svgBlob = new Blob([svgMarkup], { type: 'image/svg+xml;charset=utf-8' });
  const svgUrl = URL.createObjectURL(svgBlob);

  try {
    const img = await new Promise<HTMLImageElement>((resolve, reject) => {
      const image = new Image();
      image.onload = () => resolve(image);
      image.onerror = () => reject(new Error('生成看板高清图失败，请尝试使用「导出 PDF 汇报」'));
      image.src = svgUrl;
    });

    const dpr = Math.min(window.devicePixelRatio || 2, 2);
    const outCanvas = document.createElement('canvas');
    outCanvas.width = Math.round(totalWidth * dpr);
    outCanvas.height = Math.round(totalHeight * dpr);
    const ctx = outCanvas.getContext('2d');
    if (!ctx) throw new Error('浏览器 Canvas 上下文不可用');

    ctx.scale(dpr, dpr);
    ctx.fillStyle = bg;
    ctx.fillRect(0, 0, totalWidth, totalHeight);
    ctx.drawImage(img, 0, 0, totalWidth, totalHeight);

    const pngBlob = await new Promise<Blob | null>((resolve) =>
      outCanvas.toBlob((b) => resolve(b), 'image/png', 1.0)
    );
    if (!pngBlob) throw new Error('PNG 编码失败');

    const safeName = (opts.title || 'dashboard').replace(/[\\/:*?"<>|]/g, '_');
    const dateTag = new Date().toISOString().slice(0, 10);
    const downloadUrl = URL.createObjectURL(pngBlob);
    const a = document.createElement('a');
    a.href = downloadUrl;
    a.download = `${safeName}_${dateTag}.png`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(downloadUrl), 3000);
  } finally {
    URL.revokeObjectURL(svgUrl);
  }
}

/**
 * 纯前端离线整板导出矢量 PDF 汇报稿（横向 A4，保留主题背景色与高清 ECharts 图表）。
 */
export async function exportDashboardAsPdf(
  sourceEl: HTMLElement,
  opts: DashboardExportOptions
): Promise<void> {
  const css = collectDocumentCss();
  const cloned = cloneWithCanvasSnapshots(sourceEl);
  const bg = getThemeBg(opts.theme);

  const iframe = document.createElement('iframe');
  iframe.style.position = 'fixed';
  iframe.style.right = '0';
  iframe.style.bottom = '0';
  iframe.style.width = '1280px';
  iframe.style.height = '900px';
  iframe.style.opacity = '0';
  iframe.style.pointerEvents = 'none';
  iframe.style.border = 'none';
  document.body.appendChild(iframe);

  const doc = iframe.contentDocument || iframe.contentWindow?.document;
  if (!doc) {
    iframe.remove();
    throw new Error('无法创建 PDF 导出预览容器');
  }

  doc.open();
  doc.write(`<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <title>${escapeHtml(opts.title)} - 数据看板汇报</title>
  <style>
    ${css}
    @page {
      size: A4 landscape;
      margin: 10mm;
    }
    html, body {
      margin: 0;
      padding: 0;
      background: ${bg} !important;
      -webkit-print-color-adjust: exact !important;
      print-color-adjust: exact !important;
    }
    .pdf-print-shell {
      padding: 16px 20px;
      background: ${bg};
      min-height: 100vh;
      box-sizing: border-box;
    }
    .canvas-item {
      break-inside: avoid;
      page-break-inside: avoid;
    }
  </style>
</head>
<body>
  <div class="dashboard-workspace theme-${opts.theme} pdf-print-shell">
    ${buildExportHeaderHtml(opts)}
    ${cloned.outerHTML}
  </div>
</body>
</html>`);
  doc.close();

  await new Promise<void>((resolve) => {
    const imgs = Array.from(doc.querySelectorAll('img'));
    if (!imgs.length) {
      setTimeout(resolve, 180);
      return;
    }
    let loaded = 0;
    const done = () => {
      loaded += 1;
      if (loaded >= imgs.length) setTimeout(resolve, 150);
    };
    imgs.forEach((img) => {
      if (img.complete) done();
      else {
        img.onload = done;
        img.onerror = done;
      }
    });
    setTimeout(resolve, 1200);
  });

  iframe.contentWindow?.focus();
  iframe.contentWindow?.print();
  setTimeout(() => iframe.remove(), 2500);
}
