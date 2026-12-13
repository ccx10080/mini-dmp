<template>
  <div
    class="canvas-zoom-viewport"
    :class="{ 'is-mobile-zoomable': pinchZoomEnabled, 'is-zoomed': zoomScale !== 1 }"
    @touchstart="onTouchStart"
    @touchmove="onTouchMove"
    @touchend="onTouchEnd"
    @touchcancel="onTouchEnd"
    @wheel="onWheel"
  >
  <div
    ref="gridRef"
    class="dashboard-canvas"
    :class="[
      { 'is-edit-mode': editMode },
      `bp-${effectiveBreakpoint}`,
    ]"
    :style="canvasGridStyle"
  >
    <!-- 拖拽/缩放落点阴影预览（仅桌面 12 列模式） -->
    <div
      v-if="ghostPos && effectiveBreakpoint === 'desktop'"
      class="canvas-ghost"
      :style="itemGridStyle(ghostPos)"
    >
      <span>{{ ghostPos.w }} 列 × {{ ghostPos.h }} 行</span>
    </div>

    <div
      v-for="(w, idx) in renderedWidgets"
      :key="w.id"
      class="canvas-item"
      :class="{
        'is-mobile-hidden': effectiveBreakpoint === 'mobile' && w.mobile?.hidden,
      }"
      :style="resolveItemStyle(w)"
    >
      <!-- 移动端编辑态专属：上移 / 下移 / 显隐控制条 -->
      <div
        v-if="effectiveBreakpoint === 'mobile' && editMode"
        class="mobile-item-bar"
      >
        <span class="mobile-order-badge">#{{ idx + 1 }}</span>
        <span v-if="w.mobile?.hidden" class="mobile-hidden-tag">移动端已隐藏</span>
        <a-space size="mini" style="margin-left: auto">
          <a-button
            size="mini"
            type="text"
            :disabled="idx === 0"
            @click.stop="emit('move-mobile', w.id, -1)"
          >
            ↑ 上移
          </a-button>
          <a-button
            size="mini"
            type="text"
            :disabled="idx === renderedWidgets.length - 1"
            @click.stop="emit('move-mobile', w.id, 1)"
          >
            ↓ 下移
          </a-button>
          <a-button
            size="mini"
            type="text"
            :status="w.mobile?.hidden ? 'success' : 'warning'"
            @click.stop="emit('toggle-mobile-hidden', w.id)"
          >
            {{ w.mobile?.hidden ? '恢复显示' : '手机隐藏' }}
          </a-button>
        </a-space>
      </div>

      <WidgetShell
        :widget="w"
        :data-state="widgetDataMap[w.id] || emptyState"
        :edit-mode="editMode && effectiveBreakpoint === 'desktop'"
        :selected="selectedWidgetId === w.id"
        :dragging="activeWidgetId === w.id"
        @select="(id) => emit('select', id)"
        @refresh="(id) => emit('refresh', id)"
        @configure="(id) => emit('configure', id)"
        @duplicate="(id) => emit('duplicate', id)"
        @rename="(id, title) => emit('rename', id, title)"
        @remove="(id) => emit('remove', id)"
        @expand="(widget) => emit('expand', widget)"
        @open-adhoc="(app) => emit('open-adhoc', app)"
        @open-api="(appId) => emit('open-api', appId)"
        @start-drag="onStartDrag"
        @start-resize="onStartResize"
      />
    </div>
  </div>

  <!-- 移动端手势缩放快捷悬浮条（支持双指捏合 / 双击 / 触控板捏合） -->
  <div v-if="pinchZoomEnabled" class="mobile-zoom-fab">
    <button type="button" class="zoom-fab-btn" title="缩小画布" @click="zoomOut">−</button>
    <button type="button" class="zoom-fab-val" title="点击重置为 100%" @click="resetZoom">
      {{ zoomPercent }}%
    </button>
    <button type="button" class="zoom-fab-btn" title="放大画布" @click="zoomIn">+</button>
  </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import WidgetShell from './WidgetShell.vue';
import { widgetRegistry } from '../core/registry';
import { useTouchPinchZoom } from '../core/useTouchPinchZoom';
import type {
  DashboardLayoutConfig,
  DashboardWidgetInstance,
  WidgetDataState,
  WidgetPosition,
} from '../core/types';
import type { SavedDataApp } from '../../../utils/dataAppsStore';

export type CanvasViewportMode = 'auto' | 'desktop' | 'tablet' | 'mobile';

const props = withDefaults(
  defineProps<{
    widgets: DashboardWidgetInstance[];
    layout: DashboardLayoutConfig;
    widgetDataMap: Record<string, WidgetDataState>;
    editMode: boolean;
    selectedWidgetId?: string;
    viewportMode?: CanvasViewportMode;
  }>(),
  {
    viewportMode: 'auto',
  }
);

const emit = defineEmits<{
  (e: 'select', id: string): void;
  (e: 'refresh', id: string): void;
  (e: 'configure', id: string): void;
  (e: 'duplicate', id: string): void;
  (e: 'rename', id: string, title: string): void;
  (e: 'remove', id: string): void;
  (e: 'expand', widget: DashboardWidgetInstance): void;
  (e: 'open-adhoc', app: SavedDataApp): void;
  (e: 'open-api', appId: string): void;
  (e: 'update-pos', id: string, pos: WidgetPosition): void;
  (e: 'move-mobile', id: string, delta: -1 | 1): void;
  (e: 'toggle-mobile-hidden', id: string): void;
}>();

const emptyState: WidgetDataState = { loading: false, rows: [], meta: null };
const gridRef = ref<HTMLDivElement | null>(null);
const containerWidth = ref<number>(typeof window !== 'undefined' ? window.innerWidth : 1280);
const activeWidgetId = ref<string | null>(null);
const ghostPos = ref<WidgetPosition | null>(null);
let resizeObserver: ResizeObserver | null = null;

const cols = computed(() => props.layout?.cols || 12);
const rowHeight = computed(() => props.layout?.rowHeight || 84);
const gap = computed(() => props.layout?.gap || 14);

const effectiveBreakpoint = computed<'desktop' | 'tablet' | 'mobile'>(() => {
  if (props.viewportMode === 'mobile') return 'mobile';
  if (props.viewportMode === 'tablet') return 'tablet';
  if (props.viewportMode === 'desktop') return 'desktop';
  if (containerWidth.value < 768) return 'mobile';
  if (containerWidth.value < 1040) return 'tablet';
  return 'desktop';
});

const pinchZoomEnabled = computed(() => effectiveBreakpoint.value === 'mobile' && !props.editMode);
const {
  scale: zoomScale,
  zoomPercent,
  zoomIn,
  zoomOut,
  resetZoom,
  onTouchStart,
  onTouchMove,
  onTouchEnd,
  onWheel,
} = useTouchPinchZoom({ minScale: 0.85, maxScale: 2.2, step: 0.2, enabled: pinchZoomEnabled });

watch(pinchZoomEnabled, (enabled) => {
  if (!enabled && zoomScale.value !== 1) {
    resetZoom();
  }
});

function readingOrderCompare(a: DashboardWidgetInstance, b: DashboardWidgetInstance): number {
  const ao = a.mobile?.order;
  const bo = b.mobile?.order;
  if (ao !== undefined && bo !== undefined && ao !== bo) return ao - bo;
  if (ao !== undefined && bo === undefined) return -1;
  if (ao === undefined && bo !== undefined) return 1;
  if (a.pos.y !== b.pos.y) return a.pos.y - b.pos.y;
  return a.pos.x - b.pos.x;
}

const renderedWidgets = computed<DashboardWidgetInstance[]>(() => {
  if (effectiveBreakpoint.value === 'desktop') {
    return props.widgets;
  }
  const sorted = [...props.widgets].sort(readingOrderCompare);
  if (effectiveBreakpoint.value === 'mobile' && !props.editMode) {
    return sorted.filter((w) => !w.mobile?.hidden);
  }
  return sorted;
});

const canvasGridStyle = computed(() => {
  const base: Record<string, string> =
    effectiveBreakpoint.value === 'mobile'
      ? {
          gridTemplateColumns: 'minmax(0, 1fr)',
          gap: '10px',
        }
      : effectiveBreakpoint.value === 'tablet'
      ? {
          gridTemplateColumns: 'repeat(2, minmax(0, 1fr))',
          gap: '12px',
        }
      : {
          gridTemplateColumns: `repeat(${cols.value}, minmax(0, 1fr))`,
          gridAutoRows: `${rowHeight.value}px`,
          gap: `${gap.value}px`,
        };
  if (pinchZoomEnabled.value && Math.abs(zoomScale.value - 1) >= 0.005) {
    base.transform = `scale(${zoomScale.value})`;
    base.transformOrigin = 'top left';
  }
  return base;
});

function itemGridStyle(pos: WidgetPosition) {
  const safeX = Math.max(0, Math.min(cols.value - 1, Math.round(pos.x)));
  const safeW = Math.max(1, Math.min(cols.value - safeX, Math.round(pos.w)));
  const safeY = Math.max(0, Math.round(pos.y));
  const safeH = Math.max(1, Math.round(pos.h));
  return {
    gridColumn: `${safeX + 1} / span ${safeW}`,
    gridRow: `${safeY + 1} / span ${safeH}`,
  };
}

function resolveMobileHeight(w: DashboardWidgetInstance): string {
  switch (w.type) {
    case 'kpi-card':
      return '138px';
    case 'global-filter':
    case 'date-range-filter':
      return 'auto';
    case 'gauge-chart':
      return '250px';
    case 'markdown-text':
      return 'auto';
    case 'chinese-report':
      return '380px';
    case 'geo-map':
      return '380px';
    case 'tab-container':
      return '360px';
    default:
      return '320px';
  }
}

function resolveItemStyle(w: DashboardWidgetInstance) {
  if (effectiveBreakpoint.value === 'desktop') {
    return itemGridStyle(activeWidgetId.value === w.id && ghostPos.value ? ghostPos.value : w.pos);
  }
  if (effectiveBreakpoint.value === 'tablet') {
    const spanFull = w.pos.w >= 6 || ['chinese-report', 'tab-container', 'geo-map'].includes(w.type);
    const hPx = Math.max(148, Math.round(w.pos.h * rowHeight.value));
    return {
      gridColumn: spanFull ? '1 / -1' : 'span 1',
      minHeight: `${Math.min(hPx, 420)}px`,
      height: w.type === 'kpi-card' ? '156px' : `${Math.min(hPx, 420)}px`,
    };
  }
  const mh = resolveMobileHeight(w);
  return {
    gridColumn: '1 / -1',
    minHeight: mh === 'auto' ? '92px' : mh,
    height: mh,
  };
}

let mode: 'drag' | 'resize' | null = null;
let startX = 0;
let startY = 0;
let origPos: WidgetPosition | null = null;
let minW = 2;
let minH = 2;

function getColUnitWidth(): number {
  const el = gridRef.value;
  if (!el) return 96;
  const totalWidth = el.clientWidth;
  return (totalWidth + gap.value) / cols.value;
}

function onPointerMove(ev: PointerEvent) {
  if (!mode || !origPos || !activeWidgetId.value) return;
  const dx = ev.clientX - startX;
  const dy = ev.clientY - startY;
  const colStep = Math.max(getColUnitWidth(), 32);
  const rowStep = rowHeight.value + gap.value;
  const deltaCols = Math.round(dx / colStep);
  const deltaRows = Math.round(dy / rowStep);

  if (mode === 'drag') {
    const nextX = Math.max(0, Math.min(cols.value - origPos.w, origPos.x + deltaCols));
    const nextY = Math.max(0, origPos.y + deltaRows);
    ghostPos.value = { x: nextX, y: nextY, w: origPos.w, h: origPos.h };
  } else if (mode === 'resize') {
    const nextW = Math.max(minW, Math.min(cols.value - origPos.x, origPos.w + deltaCols));
    const nextH = Math.max(minH, Math.min(12, origPos.h + deltaRows));
    ghostPos.value = { x: origPos.x, y: origPos.y, w: nextW, h: nextH };
  }
}

function onPointerUp() {
  if (activeWidgetId.value && ghostPos.value) {
    emit('update-pos', activeWidgetId.value, { ...ghostPos.value });
  }
  cleanupListeners();
}

function cleanupListeners() {
  window.removeEventListener('pointermove', onPointerMove);
  window.removeEventListener('pointerup', onPointerUp);
  mode = null;
  activeWidgetId.value = null;
  ghostPos.value = null;
  origPos = null;
}

function onStartDrag(ev: PointerEvent, widget: DashboardWidgetInstance) {
  if (!props.editMode || effectiveBreakpoint.value !== 'desktop' || ev.button !== 0) return;
  emit('select', widget.id);
  mode = 'drag';
  activeWidgetId.value = widget.id;
  startX = ev.clientX;
  startY = ev.clientY;
  origPos = { ...widget.pos };
  ghostPos.value = { ...widget.pos };
  window.addEventListener('pointermove', onPointerMove);
  window.addEventListener('pointerup', onPointerUp);
}

function onStartResize(ev: PointerEvent, widget: DashboardWidgetInstance) {
  if (!props.editMode || effectiveBreakpoint.value !== 'desktop' || ev.button !== 0) return;
  emit('select', widget.id);
  const plugin = widgetRegistry.get(widget.type);
  minW = plugin?.defaultSize.minW || 2;
  minH = plugin?.defaultSize.minH || 2;
  mode = 'resize';
  activeWidgetId.value = widget.id;
  startX = ev.clientX;
  startY = ev.clientY;
  origPos = { ...widget.pos };
  ghostPos.value = { ...widget.pos };
  window.addEventListener('pointermove', onPointerMove);
  window.addEventListener('pointerup', onPointerUp);
}

onMounted(() => {
  if (gridRef.value && typeof ResizeObserver !== 'undefined') {
    containerWidth.value = gridRef.value.clientWidth || window.innerWidth;
    resizeObserver = new ResizeObserver((entries) => {
      const w = entries[0]?.contentRect?.width;
      if (w && w > 0) containerWidth.value = w;
    });
    resizeObserver.observe(gridRef.value);
  }
});

onBeforeUnmount(() => {
  cleanupListeners();
  resizeObserver?.disconnect();
  resizeObserver = null;
});
</script>

<style scoped>
.canvas-zoom-viewport {
  position: relative;
  width: 100%;
}
.canvas-zoom-viewport.is-mobile-zoomable {
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
  touch-action: pan-x pan-y;
}
.canvas-zoom-viewport.is-zoomed {
  padding-bottom: 44px;
}
.mobile-zoom-fab {
  position: sticky;
  bottom: 12px;
  margin-left: auto;
  margin-top: 10px;
  width: fit-content;
  z-index: 20;
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 3px 6px;
  border-radius: 999px;
  background: rgba(29, 33, 41, 0.86);
  backdrop-filter: blur(8px);
  color: #ffffff;
  box-shadow: 0 6px 18px rgba(15, 23, 42, 0.22);
}
.zoom-fab-btn,
.zoom-fab-val {
  border: none;
  background: transparent;
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  padding: 2px 7px;
  border-radius: 999px;
  line-height: 1.4;
}
.zoom-fab-btn:hover,
.zoom-fab-val:hover {
  background: rgba(255, 255, 255, 0.16);
}
.zoom-fab-val {
  min-width: 48px;
  text-align: center;
  font-variant-numeric: tabular-nums;
}
.dashboard-canvas {
  display: grid;
  position: relative;
  min-height: 460px;
  align-content: start;
  transition: transform 0.08s ease-out;
}
.dashboard-canvas.bp-mobile {
  min-height: 240px;
}
.dashboard-canvas.is-edit-mode {
  padding: 12px;
  border-radius: 12px;
  background-color: var(--dmp-surface-subtle, #f7f8fa);
  background-image: radial-gradient(rgba(22, 93, 255, 0.16) 1px, transparent 1px);
  background-size: 20px 20px;
  border: 1px dashed rgba(22, 93, 255, 0.28);
}
.dashboard-canvas.bp-mobile.is-edit-mode {
  padding: 8px;
}
.canvas-item {
  min-width: 0;
  min-height: 0;
  z-index: 2;
  display: flex;
  flex-direction: column;
}
.canvas-item.is-mobile-hidden {
  opacity: 0.45;
  filter: grayscale(0.5);
}
.mobile-item-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 3px 8px;
  margin-bottom: 4px;
  border-radius: 6px;
  background: rgba(22, 93, 255, 0.08);
  border: 1px dashed rgba(22, 93, 255, 0.3);
  font-size: 11px;
  flex-shrink: 0;
}
.mobile-order-badge {
  font-weight: 700;
  color: #165dff;
}
.mobile-hidden-tag {
  color: #ff7d00;
  font-weight: 600;
}
.canvas-ghost {
  border-radius: 10px;
  border: 2px dashed #165dff;
  background: rgba(22, 93, 255, 0.08);
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 600;
  color: #165dff;
  pointer-events: none;
}
</style>
