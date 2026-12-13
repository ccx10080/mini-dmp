<template>
  <a-modal
    :visible="visible"
    :footer="false"
    :width="'min(1080px, 96vw)'"
    :modal-style="{ maxWidth: '96vw', padding: 0 }"
    :body-style="{ padding: '12px' }"
    unmount-on-close
    @cancel="emit('close')"
  >
    <template #title>
      <div class="zoom-modal-header">
        <div class="zoom-modal-title">
          <strong>{{ widget?.title || '组件放大视图' }}</strong>
          <a-tag v-if="plugin?.badge" size="small" color="arcoblue" bordered>{{ plugin.badge }}</a-tag>
          <span class="zoom-hint">支持双指捏合 / 触控板缩放</span>
        </div>
        <a-space size="mini" class="zoom-controls">
          <a-button size="mini" @click="zoomOut">−</a-button>
          <a-button size="mini" type="outline" @click="resetZoom">{{ zoomPercent }}%</a-button>
          <a-button size="mini" @click="zoomIn">+</a-button>
          <a-button
            v-if="widget && plugin?.capabilities.supportsRefresh"
            size="mini"
            type="text"
            @click="emit('refresh', widget.id)"
          >
            刷新
          </a-button>
        </a-space>
      </div>
    </template>

    <div
      class="zoom-modal-viewport"
      @touchstart="onTouchStart"
      @touchmove="onTouchMove"
      @touchend="onTouchEnd"
      @touchcancel="onTouchEnd"
      @wheel="onWheel"
    >
      <div class="zoom-modal-stage" :style="stageStyle">
        <component
          :is="plugin.renderer"
          v-if="widget && plugin"
          :widget="widget"
          :data-state="dataState"
        />
      </div>
    </div>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, watch } from 'vue';
import { widgetRegistry } from '../core/registry';
import { useTouchPinchZoom } from '../core/useTouchPinchZoom';
import type { DashboardWidgetInstance, WidgetDataState } from '../core/types';

const props = defineProps<{
  visible: boolean;
  widget: DashboardWidgetInstance | null;
  dataState: WidgetDataState;
}>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'refresh', id: string): void;
}>();

const plugin = computed(() => (props.widget ? widgetRegistry.get(props.widget.type) : undefined));

const {
  scale,
  zoomPercent,
  zoomIn,
  zoomOut,
  resetZoom,
  onTouchStart,
  onTouchMove,
  onTouchEnd,
  onWheel,
} = useTouchPinchZoom({ minScale: 0.85, maxScale: 2.5, step: 0.25 });

watch(
  () => props.visible,
  (v) => {
    if (v) resetZoom();
  }
);

const stageStyle = computed(() => {
  const s = scale.value;
  if (Math.abs(s - 1) < 0.005) {
    return { width: '100%', height: '100%' };
  }
  return {
    width: '100%',
    height: '100%',
    transform: `scale(${s})`,
    transformOrigin: 'top left',
  };
});
</script>

<style scoped>
.zoom-modal-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  width: 100%;
  padding-right: 22px;
}
.zoom-modal-title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.zoom-hint {
  font-size: 11px;
  font-weight: 400;
  color: var(--dmp-text-secondary, #86909c);
}
.zoom-modal-viewport {
  height: min(74vh, 640px);
  overflow: auto;
  -webkit-overflow-scrolling: touch;
  border-radius: 8px;
  background: var(--dmp-surface, #ffffff);
  border: 1px solid var(--dmp-border, #e5e6eb);
  padding: 10px;
  touch-action: pan-x pan-y;
}
.zoom-modal-stage {
  display: flex;
  flex-direction: column;
  height: 100%;
  transition: transform 0.08s ease-out;
}
@media (max-width: 768px) {
  .zoom-hint {
    display: none;
  }
  .zoom-modal-viewport {
    height: 76vh;
    padding: 6px;
  }
}
</style>
