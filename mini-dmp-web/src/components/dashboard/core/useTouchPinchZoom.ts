import { computed, ref, type Ref } from 'vue';

export interface TouchPinchZoomOptions {
  minScale?: number;
  maxScale?: number;
  step?: number;
  enabled?: Ref<boolean>;
}

function getTouchDistance(touches: TouchList): number {
  if (touches.length < 2) return 0;
  const dx = touches[0].clientX - touches[1].clientX;
  const dy = touches[0].clientY - touches[1].clientY;
  return Math.hypot(dx, dy);
}

/**
 * 移动端双指手势缩放 + 双击放大/复位 + 触控板 Ctrl/Cmd 滚轮缩放。
 * 单指纵向滚动保持原生流畅，仅在检测到双指捏合时拦截默认缩放。
 */
export function useTouchPinchZoom(options: TouchPinchZoomOptions = {}) {
  const minScale = options.minScale ?? 0.85;
  const maxScale = options.maxScale ?? 2.4;
  const step = options.step ?? 0.2;

  const scale = ref(1);
  const isPinching = ref(false);

  let pinchStartDist = 0;
  let pinchStartScale = 1;
  let lastTapAt = 0;

  const zoomPercent = computed(() => Math.round(scale.value * 100));

  function clamp(v: number): number {
    return Math.min(maxScale, Math.max(minScale, Math.round(v * 100) / 100));
  }

  function isEnabled(): boolean {
    return options.enabled ? options.enabled.value : true;
  }

  function zoomIn() {
    scale.value = clamp(scale.value + step);
  }

  function zoomOut() {
    scale.value = clamp(scale.value - step);
  }

  function resetZoom() {
    scale.value = 1;
  }

  function onTouchStart(ev: TouchEvent) {
    if (!isEnabled()) return;
    if (ev.touches.length === 2) {
      isPinching.value = true;
      pinchStartDist = getTouchDistance(ev.touches);
      pinchStartScale = scale.value;
      return;
    }
    if (ev.touches.length === 1) {
      const target = ev.target as HTMLElement | null;
      // 避免拦截按钮、输入框或下拉框上的快速点击
      if (target && target.closest('button, input, select, textarea, a, .arco-select, .arco-btn')) {
        return;
      }
      const now = Date.now();
      if (now - lastTapAt < 280) {
        scale.value = scale.value > 1.05 ? 1 : 1.45;
        lastTapAt = 0;
      } else {
        lastTapAt = now;
      }
    }
  }

  function onTouchMove(ev: TouchEvent) {
    if (!isEnabled()) return;
    if (ev.touches.length === 2 && isPinching.value && pinchStartDist > 0) {
      ev.preventDefault();
      const dist = getTouchDistance(ev.touches);
      if (dist > 0) {
        scale.value = clamp(pinchStartScale * (dist / pinchStartDist));
      }
    }
  }

  function onTouchEnd(ev: TouchEvent) {
    if (ev.touches.length < 2) {
      isPinching.value = false;
      pinchStartDist = 0;
    }
  }

  function onWheel(ev: WheelEvent) {
    if (!isEnabled()) return;
    // 仅响应 Mac 触控板捏合（浏览器映射为 ctrlKey + wheel）或 Cmd+滚轮
    if (!ev.ctrlKey && !ev.metaKey) return;
    ev.preventDefault();
    const delta = ev.deltaY < 0 ? 0.1 : -0.1;
    scale.value = clamp(scale.value + delta);
  }

  return {
    scale,
    isPinching,
    zoomPercent,
    zoomIn,
    zoomOut,
    resetZoom,
    onTouchStart,
    onTouchMove,
    onTouchEnd,
    onWheel,
  };
}
