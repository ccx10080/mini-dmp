<template>
  <div class="md-widget" v-html="renderedHtml" />
</template>

<script setup lang="ts">
import { computed } from 'vue';
import type { DashboardWidgetInstance, WidgetDataState } from '../core/types';

const props = defineProps<{
  widget: DashboardWidgetInstance;
  dataState: WidgetDataState;
}>();

function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function renderInline(line: string): string {
  return escapeHtml(line)
    .replace(/`([^`]+)`/g, '<code>$1</code>')
    .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    .replace(/\*([^*]+)\*/g, '<em>$1</em>');
}

const renderedHtml = computed(() => {
  const src = String(props.widget.props?.content || '').trim();
  if (!src) {
    return '<p class="md-empty">暂无文本内容，点击右上角「配置」编辑 Markdown 说明。</p>';
  }
  const lines = src.split(/\r?\n/);
  const out: string[] = [];
  let inList = false;

  const closeList = () => {
    if (inList) {
      out.push('</ul>');
      inList = false;
    }
  };

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line) {
      closeList();
      continue;
    }
    if (line.startsWith('### ')) {
      closeList();
      out.push(`<h4>${renderInline(line.slice(4))}</h4>`);
    } else if (line.startsWith('## ')) {
      closeList();
      out.push(`<h3>${renderInline(line.slice(3))}</h3>`);
    } else if (line.startsWith('# ')) {
      closeList();
      out.push(`<h2>${renderInline(line.slice(2))}</h2>`);
    } else if (line.startsWith('> ')) {
      closeList();
      out.push(`<blockquote>${renderInline(line.slice(2))}</blockquote>`);
    } else if (line.startsWith('- ') || line.startsWith('* ')) {
      if (!inList) {
        out.push('<ul>');
        inList = true;
      }
      out.push(`<li>${renderInline(line.slice(2))}</li>`);
    } else {
      closeList();
      out.push(`<p>${renderInline(line)}</p>`);
    }
  }
  closeList();
  return out.join('');
});
</script>

<style scoped>
.md-widget {
  height: 100%;
  overflow: auto;
  font-size: 13px;
  line-height: 1.65;
  color: var(--dmp-text);
  padding: 2px 4px;
}
.md-widget :deep(h2),
.md-widget :deep(h3),
.md-widget :deep(h4) {
  margin: 4px 0 8px;
  font-weight: 600;
  color: var(--dmp-text);
}
.md-widget :deep(h4) {
  font-size: 14px;
}
.md-widget :deep(p) {
  margin: 0 0 8px;
}
.md-widget :deep(ul) {
  margin: 0 0 8px;
  padding-left: 18px;
}
.md-widget :deep(li) {
  margin-bottom: 5px;
}
.md-widget :deep(code) {
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 12px;
  background: rgba(22, 93, 255, 0.08);
  color: #165dff;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.md-widget :deep(blockquote) {
  margin: 8px 0 0;
  padding: 8px 12px;
  border-left: 3px solid #165dff;
  background: var(--dmp-surface-subtle, #f7f8fa);
  border-radius: 0 6px 6px 0;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.md-widget :deep(.md-empty) {
  color: var(--dmp-text-secondary);
  font-size: 12px;
}
</style>
